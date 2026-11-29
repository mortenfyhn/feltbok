package io.github.mortenfyhn.feltbok

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { LIST, SEARCH, DETAIL, LOCALITY, COOBS, SYNC, SETTINGS, ARCHIVE }

/**
 * Single source of truth for the UI. Holds the day's notes (persisted), the live
 * GPS fix, and the draft being added/edited. The whole app is four screens driven
 * by [screen]; there's no nav library - overkill for this.
 */
class MainViewModel(private val platform: Platform) : ViewModel() {
    private val storage = platform.storage
    private val tracker = platform.location

    // Parsing the ~80k bundled localities takes ~0.9 s (Zenfone 8), so load them off the main thread and
    // fill this observable list when ready - the app shows the notes list instantly meanwhile.
    // Nothing on the first screen needs localities; nearest()/the picker just see an empty list
    // until it populates (a beat later), then recompose.
    val localities = mutableStateListOf<Locality>()

    /** Whether you've fetched your own localities (the footer then offers to update them). Derived,
     *  so the ~80k scan runs only when [localities] changes, not on every recomposition of the
     *  list screen - that scan was most of the list's lag on an iPhone 7. */
    val species: List<Species> = loadSpecies(storage) + loadOtherTaxa(storage)

    /** Species normalized (folded forms, token splits) for the search scorer - never per keystroke.
     *  Cached per active-language set ([LangPrefs.searchLangs]) and rebuilt only when that changes,
     *  so toggling the search language costs one re-prepare, not one per keystroke. */
    private var searchIndexCache: Pair<Set<Lang>, List<PreparedSpecies>>? = null
    private fun searchIndex(): List<PreparedSpecies> {
        val langs = langPrefs.searchLangs
        searchIndexCache?.let { if (it.first == langs) return it.second }
        return prepare(species, langs).also { searchIndexCache = langs to it }
    }

    /** Status code (Rødlista 2021 or Fremmedartslista 2023) by scientific name, for the badge. */
    private val statusByLatin: Map<String, String> =
        species.filter { it.status.isNotBlank() }.associate { it.latin to it.status }
    fun statusFor(latin: String): String = statusByLatin[latin] ?: ""

    // ---- species-name language preference (#155) ----
    private val speciesByLatin: Map<String, Species> = species.associateBy { it.latin }

    /** The chosen display languages (primary + optional secondary); observable so changing them on
     *  the Settings screen relabels the species list and note rows without a restart. */
    var langPrefs by mutableStateOf(loadLangPrefs(storage, LangPrefs(Country.defaultPrimary, Country.defaultSecondary))); private set

    fun updateLangPrefs(prefs: LangPrefs) {
        langPrefs = prefs
        saveLangPrefs(storage, prefs)
    }

    /** Swedish names are shown with an initial capital ("Svartvit flugsnappare"); Norwegian stays
     *  all-lower-case and Latin keeps its own capitalised genus, so only SVENSK is transformed (#155).
     *  Display-only: the stored data (and the export name) stay lower-case. */
    private fun cap(name: String, lang: Lang) =
        if (lang == Lang.SVENSK) name.replaceFirstChar { it.uppercaseChar() } else name

    /** A species' name in [lang], falling back to Latin when a source lacks that name (e.g. IOC has
     *  no Swedish for a Norwegian-only vagrant) - Latin is the universal common denominator, so a
     *  primary name never shows blank. */
    private fun Species.display(lang: Lang): String {
        val raw = name(lang)
        return if (raw.isBlank()) latin else cap(raw, lang)
    }

    fun primaryName(s: Species): String = s.display(langPrefs.primary)

    /** The secondary name to show under the primary, or null when it's blank (a source lacks it) or
     *  would just repeat the primary (e.g. same language, or a missing name fell back to Latin). The
     *  repeat test is on the raw names so a case-only difference (Grågås/grågås) still collapses. */
    fun secondaryName(s: Species): String? {
        val sec = s.name(langPrefs.secondary)
        val pri = s.name(langPrefs.primary).ifBlank { s.latin }
        return if (sec.isBlank() || sec.equals(pri, ignoreCase = true)) null else cap(sec, langPrefs.secondary)
    }

    /** The primary display name for a species identified by [latin], resolved so it honours the
     *  current language choice; [fallback] (the stored name) is used if the latin isn't loaded. */
    fun nameForLatin(latin: String, fallback: String): String =
        speciesByLatin[latin]?.let { primaryName(it) } ?: cap(fallback, Country.exportLang)

    /** The primary display name for a saved note (see [nameForLatin]). */
    fun noteName(n: Note): String = nameForLatin(n.latin, n.species)

    /** The secondary display name for the species identified by [latin] (see [secondaryName]), or
     *  null when there's no secondary to show or the species isn't loaded. Used by the editor's
     *  picked-species row so it shows the chosen primary + secondary, like the search results. */
    fun secondaryNameForLatin(latin: String): String? = speciesByLatin[latin]?.let { secondaryName(it) }

    val notes = mutableStateListOf<Note>().apply {
        platform.importSeedNotes()   // dev-build only: import a pushed seed file, if any (see importSeedNotes)
        addAll(loadNotes(storage))
    }

    /** True while the list shows its marking chrome. Derived from [selected], so clearing the last
     *  mark (tapping it off, or clearing a day that held it) leaves marking. Wrapped in
     *  [derivedStateOf] so a screen reading it recomposes only when marking starts or ends - the
     *  drag-select auto-scroll mutates [selected] every frame, and reading the list directly would
     *  recompose the whole screen each frame. */
    val selectionMode: Boolean get() = selectionActive.value

    /** True while the DETAIL screen is editing the whole selection at once (#120), rather than one
     *  note. The editor reuses the same draft; [batchBaseline] records the seeded values so save
     *  applies only the fields you actually changed. See [startBatchEdit] / [commitBatchEdit]. */
    var batchEditing by mutableStateOf(false); private set

    /** Notes marked for a bulk action (delete/export). A tap toggles a mark instead of opening the
     *  editor; selection mode is entered by long-pressing a note or a day header. */
    val selected = mutableStateListOf<Long>()
    private val selectionActive = derivedStateOf { selected.isNotEmpty() }
    fun toggleSelect(id: Long) { if (!selected.remove(id)) selected.add(id) }
    fun clearSelection() { selected.clear() }

    /** Long-press entry point on a day header: enter marking and mark the whole day. */
    fun startSelectDay(ids: List<Long>) = toggleDay(ids)

    /** Enter marking on one note. The archive taps straight into this: an archived note can't
     *  be opened, so marking is all a tap can mean there, and it saves discovering the long-press. */
    fun startSelect(id: Long) = toggleSelect(id)

    /** Replace the whole marked set at once - the long-press-drag range selector paints a fresh set
     *  (a base plus the swept range) on every drag move, so shrinking the drag un-marks again. Diffed
     *  rather than clear+addAll, since a drag move usually changes the set by a handful of ids and a
     *  full rebuild would copy the whole (possibly long) selection back in on every frame. */
    fun setSelection(ids: Collection<Long>) {
        val target = ids as? Set<Long> ?: ids.toSet()
        selected.retainAll(target)
        for (id in target) if (id !in selected) selected.add(id)
    }

    /** Toggle a whole day group at once (the date header's circle). Set-maths in [toggledDay]. */
    fun toggleDay(ids: List<Long>) = setSelection(toggledDay(selected.toSet(), ids))

    /** Swipe-to-delete on a list row. */
    fun deleteNote(id: Long) = archive(notes.filter { it.id == id })

    fun deleteSelected() {
        archive(notes.filter { it.id in selected })
        clearSelection()
    }

    // ---- archive (#153): "Slett" moves notes to the archive file instead of destroying them; the
    // archive screen restores them. True deletion is deliberately absent - clearing the app's data
    // is the escape hatch if someone really wants everything gone.

    /** Archived notes for the ARCHIVE screen, loaded fresh each time it opens (the archive can be
     *  big, so it isn't parsed at startup - see loadArchive). */
    val archived = mutableStateListOf<Note>()

    /** The shared "delete" path: append [gone] to the archive, drop them from the live list, and
     *  offer the usual undo. Appending immediately (not on snackbar expiry) means an app kill can't
     *  lose them; the undo therefore also takes them back OUT of the archive (see [undo]). */
    private fun archive(gone: List<Note>) {
        if (gone.isEmpty()) return
        appendToArchive(storage, gone)
        setUndo(Undoable.Deleted(gone))
        val ids = gone.map { it.id }.toSet()
        notes.removeAll { it.id in ids }
        persist()
    }

    fun openArchive() {
        clearSelection()
        archived.clear()
        archived.addAll(loadArchive(storage))
        screen = Screen.ARCHIVE
    }

    fun closeArchive() {
        clearSelection()
        screen = Screen.LIST
    }

    /** Move the marked archived notes back to the live list (they re-sort into their day groups),
     *  and go back to that list. */
    fun restoreSelected() {
        val sel = archived.filter { it.id in selected }
        if (sel.isEmpty()) return
        archived.removeAll { it.id in selected }
        saveArchive(storage, archived.toList())
        notes.addAll(sel)
        addNewLocalitiesOf(sel)   // a restored note's brand-new spot is pickable again at once
        persist()
        flashIds = sel.map { it.id }.toSet()
        scrollToNoteId = sel.maxBy { it.time }.id
        closeArchive()
    }

    // ---- Batch edit (#120): apply fields to every marked note at once. Undoable (restores the prior
    // notes). The transform itself is pure ([applyBatchEdit]) and unit-tested; this just snapshots
    // for undo, writes back, and persists.
    private fun batchApply(change: BatchChange) {
        val ids = selected.toSet()
        if (ids.isEmpty() || change.isNoOp) return
        setUndo(Undoable.Edited(notes.filter { it.id in ids }))
        val updated = applyBatchEdit(notes, ids, change)
        for (i in notes.indices) notes[i] = updated[i]   // 1:1, order preserved (no field reorders the list)
        persist()
    }

    /** Field previews for the batch editor: the shared value across the marks, or the mix. */
    fun batchPreview(selector: (Note) -> String): String =
        batchFieldPreview(notes.filter { it.id in selected }.map(selector))

    // The pending undo offer (#122). [undoToken] bumps on each new action so the UI shows a fresh
    // snackbar; [undo] dispatches by kind. State + the "dismiss clears it" rule live in UndoOffer.
    private val undoOffer = UndoOffer()
    val undoToken: Int get() = undoOffer.token
    val undoable: Undoable? get() = undoOffer.current

    private fun setUndo(u: Undoable) = undoOffer.offer(u)

    fun undo() {
        when (val u = undoOffer.current) {
            is Undoable.Deleted -> {   // list sorts by time
                notes.addAll(u.notes)
                // They were archived at once (see archive()), so take them back out - a note must
                // never exist in both lists.
                val ids = u.notes.map { it.id }.toSet()
                saveArchive(storage, loadArchive(storage).filterNot { it.id in ids })
                persist()
                flashIds = ids
            }
            is Undoable.Discarded -> screen = Screen.DETAIL              // draft is still in the editor
            is Undoable.Edited -> { u.before.forEach { b -> notes.indexOfFirst { it.id == b.id }.takeIf { it >= 0 }?.let { notes[it] = b } }; persist() }
            is Undoable.ForgotCoObs -> {
                coObsUses.putAll(u.uses)
                saveCoObsUses(storage, coObsUses)
                dCoObs.addAll(u.onDraft.filter { it !in dCoObs })
            }
            null -> {}
        }
        undoOffer.clear()
    }

    /** Drop the pending undo without acting - the snackbar timed out or was dismissed. */
    fun dismissUndo() = undoOffer.clear()

    /** Per-species use score, keyed by scientific name: a pick count that fades with time (see
     *  [UseEntry]), so your recent picks rank above ones you logged a lot but long ago. Persisted.
     *  Keyed by latin (not the display name) so it survives a name-language change (#155); scores
     *  from the pre-#155 file (keyed by the then-displayed name) are migrated to latin on load. */
    private val uses = mutableStateMapOf<String, UseEntry>().apply {
        val byName = species.associateBy { it.norsk } + species.associateBy { it.svensk }
        loadUses(storage).forEach { (key, entry) ->
            val latin = if (species.any { it.latin == key }) key else byName[key]?.latin
            // Two legacy keys can land on one latin: keep the more recently touched entry.
            if (latin != null && (this[latin]?.lastTouched ?: Long.MIN_VALUE) < entry.lastTouched) this[latin] = entry
        }
    }

    /** Your decayed personal score for [latin] as of [now] - the soft boost folded into rankings. */
    fun useScore(latin: String, now: Long = nowMs()): Double =
        uses[latin]?.let { decayedScore(it, now) } ?: 0.0

    /** Context-aware report frequency for ranking: what's reported in the current month and near the
     *  current GPS fix. Off-season/elsewhere/rare birds drop in rank but stay findable (tiers still
     *  match). The app blends this into the commonness weight handed to [rankSpecies]. */
    private val ctxFreq = ContextualFrequency(species, loadSpeciesMonths(storage), loadSpeciesRegions(storage))

    /** The blank-search quick list: your most-recently-picked species, newest first. If the bird isn't
     *  right at the top you'd start typing anyway, so a short recents list beats a ranked blend. When
     *  you have too few recents to fill it (a fresh install, early in an outing), it's padded with what
     *  the typed search shows for an empty query - the season + use-score blend - so it's never sparse. */
    fun blankQuickList(now: Long = nowMs()): List<Species> {
        val byLatin = species.associateBy { it.latin }
        val recent = uses.entries
            .sortedByDescending { it.value.lastTouched }
            .mapNotNull { byLatin[it.key] }
        if (recent.size >= 20) return recent.take(20)
        val have = recent.mapTo(HashSet()) { it.latin }
        val month = currentMonth()
        val filler = species
            .filter { it.latin !in have }
            .sortedByDescending { blendedWeight(ctxFreq.weight(it, month, fix?.lat, fix?.lon), useScore(it.latin, now)) }
        return (recent + filler).take(20)
    }

    /** Ranked matches for a typed query: [rankSpecies] (prefix/suffix/initialism/typo tiers + a
     *  commonness multiplier), with your regulars boosted. Ranking lives in Search.kt so it's
     *  unit-benchmarked. Month + location are snapshotted once per query into the weight lambda - not
     *  re-read for each of ~600 species, and not shared across overlapping searches - off the main thread. */
    suspend fun searchResults(query: String): List<Species> {
        val index = searchIndex() // reads langPrefs on the caller (main) context before going off-thread
        return withContext(Dispatchers.Default) {
            val month = currentMonth()
            val f = fix
            val now = nowMs()
            // Snapshot context + your decayed use score into one per-species likelihood (see
            // blendedWeight) - computed once per query here, off the main thread.
            val likelihood: (Species) -> Double = { s ->
                blendedWeight(ctxFreq.weight(s, month, f?.lat, f?.lon), useScore(s.latin, now))
            }
            // distinct() collapses a species that matched on several of its names to one row,
            // keeping the higher-ranked occurrence (results are best-first).
            rankSpecies(query, index, likelihood).map { it.species }.distinct()
        }
    }

    /** Per-activity use counts, so each user's most-used activities rise to the top. */
    private val actUses = mutableStateMapOf<String, Int>().apply { putAll(loadActUses(storage)) }

    // ---- co-observers (#128): a name register for autocomplete, plus the sticky "følget mitt" party.
    /** Pick counts per co-observer name, so names you enter often surface first in the picker. */
    private val coObsUses = mutableStateMapOf<String, Int>().apply { putAll(loadCoObsUses(storage)) }

    /** The current field party ("følget mitt"), pre-filled onto every new observation and shown in
     *  the list header (#176). It follows the newest note's co-observers - whoever your latest obs
     *  credits *is* the party, so fixing that note (alone or in a batch) fixes the default for the
     *  next one, and editing older notes can't hijack it (#128) - and the header sets it directly.
     *  Stored rather than derived so a header-set party works with no notes yet and survives a
     *  restart; seeded from the newest note so nothing changes for existing data. */
    var party by mutableStateOf(loadParty(storage) ?: notes.maxByOrNull { it.time }?.coObservers ?: emptyList())
        private set

    private fun storeParty(names: List<String>) { party = names; saveParty(storage, names) }

    /** After a note write: the party follows the newest note. A delete/archive leaves it alone -
     *  losing your party because you tidied up an old note would be worse than a stale one. */
    private fun syncPartyToNewest() { notes.maxByOrNull { it.time }?.let { storeParty(it.coObservers) } }

    /** Users picked from the search, by brukeralias. A note stores a picked user as their alias (what the
     *  export links on). A name typed in before co-observers had to be users is stored as typed, and
     *  isn't in this map until it's linked to a user ([linkCoObs]). */
    val coObsUsers = mutableStateMapOf<String, AoUser>().apply { putAll(loadCoObsUsers(storage)) }

    /** The name to show for a stored co-observer: the user's name for an alias, else the text itself. */
    fun coObsName(s: String): String = coObsUsers[s]?.name ?: s

    /** Add a user from the online search to the draft. They join your list straight away (at zero
     *  uses, so ranking still counts real uses), so switching them off doesn't make them vanish. */
    fun addAoUser(u: AoUser) {
        coObsUsers[u.alias] = u
        saveCoObsUsers(storage, coObsUsers.values)
        if (u.alias !in dCoObs) dCoObs.add(u.alias)
        if (u.alias !in coObsUses) { coObsUses[u.alias] = 0; saveCoObsUses(storage, coObsUses) }
    }

    /** A name typed in before co-observers had to be users. The export refuses it until it's linked. */
    fun isUnlinked(name: String) = name !in coObsUsers

    /** Link the typed-in [name] to user [u]: the user takes its place in your list, the party, the
     *  draft and every note, so one pick fixes all of them. The note open in the editor gets it on
     *  Lagre, like any other edit there. */
    fun linkCoObs(name: String, u: AoUser) {
        coObsUsers[u.alias] = u
        saveCoObsUsers(storage, coObsUsers.values)
        coObsUses[u.alias] = (coObsUses[u.alias] ?: 0) + (coObsUses.remove(name) ?: 0)
        saveCoObsUses(storage, coObsUses)
        if (name in dCoObs) dLinked = true
        val draft = linked(dCoObs, name, u.alias)
        dCoObs.clear(); dCoObs.addAll(draft)
        if (name in party) storeParty(linked(party, name, u.alias))
        for (i in notes.indices) if (notes[i].id != editingId && name in notes[i].coObservers) {
            notes[i] = notes[i].copy(coObservers = linked(notes[i].coObservers, name, u.alias))
            recheckProblem(notes[i].id)
        }
        persist()
    }

    /** Known co-observer names for the picker (pure ordering in [coObserverOptions]). */
    fun coObserverOptions(): List<String> = coObserverOptions(coObsUses, dCoObs, ::coObsName)

    /** Toggle a name on/off the draft's co-observers. */
    fun toggleCoObs(name: String) { if (!dCoObs.remove(name)) dCoObs.add(name) }

    /** Switch everyone off the draft; the party syncs to this on save. */
    fun clearCoObs() = dCoObs.clear()

    /** Forget names entirely - drop them from the autocomplete register (so a mistyped or one-off
     *  name doesn't linger), and from the draft if there. Past notes keep their own copies, so this
     *  only prunes what you'll be *offered* going forward. Undoable, so it needs no confirm (#191). */
    fun forgetCoObs(names: Set<String>) {
        setUndo(Undoable.ForgotCoObs(names.associateWith { coObsUses[it] ?: 0 }, dCoObs.filter { it in names }))
        names.forEach { coObsUses.remove(it) }
        saveCoObsUses(storage, coObsUses)
        dCoObs.removeAll(names)
    }

    /** Aktivitet options with your most-used first, then the rest in the default order. */
    fun activityOptions(): List<String> {
        val (used, rest) = Country.activities.partition { (actUses[it] ?: 0) > 0 }
        return used.sortedByDescending { actUses[it] ?: 0 } + rest
    }

    private var screenState by mutableStateOf(Screen.LIST)
    var screen: Screen
        get() = screenState
        private set(value) {
            screenState = value
            // Back on the list after fixing notes from the export screen: return to the export screen.
            if (value == Screen.LIST) fixingForUpload?.let(::returnToUpload)
        }
    var showExport by mutableStateOf(false); private set
    var fix by mutableStateOf<GpsFix?>(null); private set
    var locationOff by mutableStateOf(false); private set

    // Id of a just-added (or restored) note the list should scroll to reveal. A fresh obs starts a new day-group
    // above the current scroll position, so the list stays anchored on the old top and the new note
    // lands off-screen unless we scroll up to it. Consumed (cleared) once shown, so returning from an
    // edit doesn't re-scroll to it.
    var scrollToNoteId by mutableStateOf<Long?>(null); private set
    fun clearScrollTarget() { scrollToNoteId = null }

    // Just-restored notes (from the papirkurv or an undone delete) the list flashes once, so you see where they landed. Cleared once shown.
    var flashIds by mutableStateOf<Set<Long>>(emptySet()); private set
    fun clearFlash() { flashIds = emptySet() }

    // Remembered locality-picker zoom, so reopening it keeps your last zoom level.
    var mapZoom = 16.0

    // The editor's scroll offset, kept while one of its pickers is open (see DetailScreen).
    var detailScroll = 0

    // ---- draft (current add/edit) ----
    // Observable so isEditing recomposes the editor when it changes without a screen switch -
    // e.g. copyAsNew turning an edit into a fresh observation in place (#110).
    private var editingId by mutableStateOf<Long?>(null)
    private var changingSpecies = false
    var dSpecies by mutableStateOf("")
    var dLatin by mutableStateOf("")
    var dCount by mutableIntStateOf(1)
    var dAge by mutableStateOf("")
    var dAct by mutableStateOf("")
    var dSex by mutableStateOf("")
    var dPub by mutableStateOf("")
    var dPriv by mutableStateOf("")
    var dLoc by mutableStateOf<Locality?>(null)
    var dTime by mutableLongStateOf(0L)
    var dEndTime by mutableStateOf<Long?>(null)   // observation end; null = single time point
    var dTimeUnknown by mutableStateOf(false)     // time-of-day left unspecified (date still known)
    var dUncertain by mutableStateOf(false)
    val dCoObs = mutableStateListOf<String>()      // co-observers on the draft (#128)
    var dHideUntil by mutableStateOf<Long?>(null)  // hide from others until this date (#181); null = not hidden

    // A co-observer on the draft was linked to a user. Lagre then has something to save, even when
    // the user's alias is the typed name itself.
    private var dLinked by mutableStateOf(false)
    val isEditing: Boolean get() = editingId != null

    /** Whether leaving the editor would actually lose work, so Back/✕ can skip the discard confirm
     *  when there's nothing to discard. A new observation is always unsaved work; an edit only
     *  counts if a field changed from the saved note, a batch edit if it would write anything. */
    /** The draft can't be exported as it is; the editor won't save it until it's fixed. */
    fun draftOddPair() = oddPair(dSex, dCount)

    fun draftHasChanges(): Boolean {
        if (dLinked) return true
        if (batchEditing) return !batchChange().isNoOp
        val orig = editingId?.let { id -> notes.firstOrNull { it.id == id } } ?: return true
        val loc = dLoc
        return dSpecies != orig.species || dLatin != orig.latin || dCount != orig.count ||
            dAge != orig.age || dAct != orig.activity || dSex != orig.sex ||
            dPub != orig.publicComment || dPriv != orig.privateComment ||
            dTime != orig.time || dEndTime != orig.endTime || dTimeUnknown != orig.timeUnknown || dUncertain != orig.uncertain ||
            dCoObs.toList() != orig.coObservers || dHideUntil != orig.hideUntil ||
            (loc?.lokalitet ?: "") != orig.locName ||
            (loc?.lat ?: 0.0) != orig.lat || (loc?.lon ?: 0.0) != orig.lon
    }

    init {
        // Load localities off the main thread, then run the steps that depend on them.
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.Default) { loadLocalities(storage, AppInfo.versionCode) }
            localities.addAll(loaded)
            localitiesLoaded = true
            onLocalitiesLoaded()
        }
        viewModelScope.launch { tracker.off.collect { locationOff = it } }
        viewModelScope.launch {
            tracker.fix.collect { f ->
                fix = f
                // Fill the locality once GPS settles, if adding and untouched. NOT in batch edit:
                // there editingId is also null and dLoc may be null (mixed localities), but a batch
                // draft must stay put until the user picks - else it'd silently relocate every note.
                if (screen == Screen.DETAIL && editingId == null && dLoc == null && !batchEditing) dLoc = currentLocality()
            }
        }
    }

    /** Localities-dependent startup, run once they've finished loading. */
    private fun onLocalitiesLoaded() {
        val before = notes.toList()
        val filled = backfillLocIds(before, localities)
        if (filled != before) { notes.clear(); notes.addAll(filled); persist() }
        // Re-add brand-new spots from saved notes, so a custom locality stays selectable
        // across restarts (until it's been uploaded and adjusted on the website).
        addNewLocalitiesOf(notes)
        nearestFix = null   // invalidate the fix-keyed memo so nearest() rescans now that we have data
        deferredLiveView?.let { (s, w, n, e) -> deferredLiveView = null; if (screen == Screen.LOCALITY) fetchLiveSites(s, w, n, e) }
    }

    /** Co-observer search by name (#128); empty on any failure. */
    suspend fun searchUsers(query: String): List<AoUser> = searchAoUsers(platform, query)
    suspend fun placeNames(lat: Double, lon: Double): List<PlaceSuggestion> = fetchPlaceNames(platform, lat, lon)

    fun startLocationUpdates() = tracker.start()
    fun stopLocationUpdates() = tracker.stop()

    // nearest() is read on every recomposition (status strip, save button) but only changes
    // when the fix does, so memoize the last full-table scan against the fix it was computed for.
    private var nearestFix: GpsFix? = null
    private var nearestLoc: Locality? = null

    // Point radii depend on the whole list, so recompute them only when the list changes.
    private var radiiFor: List<Locality>? = null
    private var radii = DoubleArray(0)

    /** Default locality for the current fix, or null until GPS settles. See [defaultLocality]. */
    fun nearest(): Locality? {
        val f = fix ?: return null
        if (f !== nearestFix) {
            nearestFix = f
            // toList() is the state list's current immutable snapshot, without a copy: iterating
            // that is several times faster than the state list itself, which tracks every read.
            val all = localities.toList()
            if (all !== radiiFor) { radiiFor = all; radii = pointRadii(all) }
            nearestLoc = defaultLocality(all, radii, f.lat, f.lon)
        }
        return nearestLoc
    }

    fun distanceTo(loc: Locality): Double? =
        fix?.let { haversine(it.lat, it.lon, loc.lat, loc.lon) }

    // The last locality you used + the fix where you used it, so a run of observations from one
    // spot "sticks" to your chosen locality instead of snapping to whatever you're closest to.
    // Observable, so the status strip follows a pick even while the list stays composed (iOS keeps
    // it under the other screens).
    private var lastUsedLoc by mutableStateOf<Locality?>(null)
    private var lastUsedFix by mutableStateOf<GpsFix?>(null)

    /** The "current" locality: keep the last one used/picked while you're still within ~50 m of
     *  where you used it; re-snap to the GPS-nearest only after a genuine move (good fix). Shown on
     *  the list and used as the default for a new observation. */
    fun currentLocality(): Locality? {
        val last = lastUsedLoc ?: return nearest()
        val from = lastUsedFix; val now = fix
        val movedAway = from != null && now != null && now.accuracyM <= 35f &&
            haversine(now.lat, now.lon, from.lat, from.lon) >= 50.0
        return if (movedAway) nearest() else last
    }

    // ---- navigation / actions ----
    fun startAdd() {
        resetDraft()
        screen = Screen.SEARCH
    }

    /** Clear the observation draft. Called when starting a new one and after saving, so a stale
     *  dTime (the id source) can't leak into the next note via a path that skips re-stamping it
     *  - e.g. createNewLocality/changeSpecies - and mint two notes with the same id. */
    private fun resetDraft() {
        editingId = null; changingSpecies = false; fromCopy = false
        dSpecies = ""; dLatin = ""; dCount = 1
        dAge = ""; dAct = ""; dSex = ""; dPub = ""; dPriv = ""; dUncertain = false
        dLoc = null; dTime = 0L; dEndTime = null; dTimeUnknown = false; dHideUntil = null; dLinked = false
        dCoObs.clear(); dCoObs.addAll(party)   // a new obs inherits the current party (#128)
    }

    fun changeSpecies() { changingSpecies = true; screen = Screen.SEARCH }

    /** The search's starting text: a typed-in species being changed, so a typo is fixed in place. */
    fun searchStart() = if (changingSpecies && dLatin.isBlank()) dSpecies else ""
    fun cancelSearch() { screen = if (dSpecies.isNotEmpty() || isEditing) Screen.DETAIL else Screen.LIST }
    fun backToDetail() { screen = Screen.DETAIL }
    fun cancel() { screen = Screen.LIST }

    /** Leave the editor, throwing away the in-progress observation/edits - no confirm, but offer an
     *  undo (#122). The draft is left intact (as [cancel] does), so undo just reopens the editor. */
    fun discardDraft() { setUndo(Undoable.Discarded(isEditing)); screen = Screen.LIST }

    fun pickSpecies(s: Species) {
        // dSpecies holds the exported Artnamn/Artsnavn: always the registry's language, whatever the
        // user displays (#155). dLatin is the stable key used for display resolution + use scores.
        dSpecies = s.name(Country.exportLang); dLatin = s.latin
        val now = nowMs()
        uses[s.latin] = bumpUse(uses[s.latin], now)
        saveUses(storage, uses)
        if (!changingSpecies && !isEditing && !batchEditing) {
            dTime = now  // stamp the entry time now
            dLoc = currentLocality()
        }
        changingSpecies = false
        screen = Screen.DETAIL
    }

    /** Commit a free-typed species name not in the checklist (#144). latin is left blank (no
     *  registry entry), which the display fallbacks (nameForLatin) tolerate; the export looks the
     *  name up on the site. No use-score bump - there's no stable latin key to attribute it to. */
    fun pickArbitrarySpecies(name: String) {
        dSpecies = name.trim(); dLatin = ""
        if (!changingSpecies && !isEditing && !batchEditing) {
            dTime = nowMs()
            dLoc = currentLocality()
        }
        changingSpecies = false
        screen = Screen.DETAIL
    }

    fun editNote(n: Note) {
        editingId = n.id; changingSpecies = false; fromCopy = false
        dSpecies = n.species; dLatin = n.latin; dCount = n.count
        dAge = n.age; dAct = n.activity; dSex = n.sex
        dPub = n.publicComment; dPriv = n.privateComment
        dTime = n.time; dEndTime = n.endTime; dTimeUnknown = n.timeUnknown; dUncertain = n.uncertain
        dCoObs.clear(); dCoObs.addAll(n.coObservers)
        dHideUntil = n.hideUntil; dLinked = false
        dLoc = localities.firstOrNull { it.lokalitet == n.locName && it.lat == n.lat && it.lon == n.lon }
            ?: Locality(n.locId, n.locName, "", "", n.lat, n.lon, 0, 0.0)
        screen = Screen.DETAIL
    }

    /** Bumped on each copyAsNew so the editor can play a slide-in: copying stays on the DETAIL
     *  screen, so without this cue the near-identical form makes it unclear a new copy was made. */
    var copyToken by mutableIntStateOf(0); private set

    // True while the draft is a copy of an existing observation (not editing it, but carrying its
    // location). Lets the picker focus on that inherited locality like editing does, instead of
    // re-centring on the GPS fix as it would for a genuinely new observation.
    var fromCopy by mutableStateOf(false); private set

    /** Commit the current draft, then keep every field as-is (species, count, location, time, …)
     *  while dropping the editing link, so the next [save] mints a new note instead of overwriting.
     *  Used to enter a run of similar observations: each Kopier saves what you've entered and hands
     *  you a prefilled copy to tweak. Committing first means editing a note and copying no longer
     *  silently loses the edits to the original (#130). The comments are observation-specific, so
     *  clear them rather than carry them into the copy (#136). */
    fun copyAsNew() {
        commitDraft(); editingId = null; changingSpecies = false; copyToken++; fromCopy = true
        dPub = ""; dPriv = ""
    }

    // True while the picker was opened from the list to set the "current" locality, rather than
    // from the observation draft. Routes selection/back to the list instead of the detail screen.
    var pickingCurrent by mutableStateOf(false); private set

    fun openLocalityPicker() { pickingCurrent = false; screen = Screen.LOCALITY }
    fun openCurrentLocalityPicker() { pickingCurrent = true; screen = Screen.LOCALITY }

    /** The locality the picker should open focused on and highlight. */
    val pickerFocus: Locality? get() = if (pickingCurrent) currentLocality() else dLoc

    fun pickLocality(loc: Locality) {
        if (pickingCurrent) {
            lastUsedLoc = loc; lastUsedFix = fix   // stick it, same as after saving an observation
            pickingCurrent = false
            screen = Screen.LIST
        } else {
            // Both a single-note edit and a batch edit (#120) live on DETAIL and edit the draft's dLoc.
            dLoc = loc; screen = Screen.DETAIL
        }
    }

    /** Leave the picker without choosing, back to wherever it was opened from. */
    fun leaveLocalityPicker() {
        if (pickingCurrent) { pickingCurrent = false; screen = Screen.LIST } else backToDetail()
    }

    // Grid cells checked since the app started -> when. Kept for the whole process, so killing the
    // app is the way to look again for a locality created on the website a moment ago; a cell is
    // also re-checked after a day, since Android can keep the process alive for days.
    private val checkedCells = HashMap<Long, Long>()

    // Ids added live this process. Each request diffs against its own copy of [localities], so two
    // overlapping requests in flight at once could otherwise both add the same locality.
    private val liveAdded = HashSet<String>()

    /** Look up public localities in and around the picker's visible box and add any we don't have
     *  (#173). Only cells not yet checked are queried, view first, within [LIVE_FETCH_BUDGET]. Silent
     *  unless something new turns up; cells left over (budget spent, or a failed request) are tried
     *  again on the next settle. */
    fun fetchLiveSites(s: Double, w: Double, n: Double, e: Double) {
        lastView = doubleArrayOf(s, w, n, e)
        // Until the bundle has loaded every site in view would look new, and be saved as such. Keep the
        // view and look it up once loading is done.
        if (!localitiesLoaded) { deferredLiveView = doubleArrayOf(s, w, n, e); return }
        fetchLive(s, w, n, e, ++liveGen, null)
    }
    var localitiesLoaded = false
        private set
    private var deferredLiveView: DoubleArray? = null
    private var lastView: DoubleArray? = null   // the picker's last settled view, for "Oppdater private lokaliteter"

    // Bumped on every map settle, so a continuation for a view the map has left stops.
    private var liveGen = 0

    /** [resume]: the groups a previous round for this same view didn't get to, if continuing.
     *  [onDone]: called when this round has finished. */
    private fun fetchLive(
        s: Double, w: Double, n: Double, e: Double, gen: Int, resume: List<List<Long>>?,
        onDone: (() -> Unit)? = null,
    ) {
        val now = nowMs()
        val groups = (resume ?: fetchGroups(s, w, n, e))
            .map { g -> g.filter { now - (checkedCells[it] ?: 0L) > 24 * 3600_000L } }.filter { it.isNotEmpty() }
        val cells = groups.flatten()
        if (cells.isEmpty()) { onDone?.invoke(); return }
        for (c in cells) checkedCells[c] = now
        viewModelScope.launch {
            val budget = RequestBudget(LIVE_FETCH_BUDGET)
            val results = groups.map { fetchCells(it, budget) { south, west, north, east -> fetchSites(platform, south, west, north, east) } }
            val done = results.flatMap { it.done }
            val rows = results.flatMap { it.rows }
            // Logged in, private rows are the sites you can see, not only your own: also other
            // people's that you've reported on. Rows don't say whose, so one we don't know is a cue
            // to fetch your own (ByUser), which may include it. Those left out go in notMine.
            if (loggedIn && rows.any { it.isPrivate }) {
                val known = localities.mapTo(HashSet()) { it.id }
                val unknown = rows.filter { it.isPrivate && it.id !in known && it.id !in notMine }.map { it.id }
                if (unknown.isNotEmpty()) refreshMySitesQuietly(unknown)
            }
            checkedCells.keys.removeAll(cells.toSet() - done.toSet())
            // Parse and diff off the main thread: ~80k localities to compare against would drop frames.
            val known = localities.toList()
            val fresh = withContext(Dispatchers.Default) {
                val names = known.associate { it.id to it.lokalitet }
                runCatching { parsePublicSites(rows) { names[it] } }.getOrDefault(emptyList())
                    .filter { it.id !in names }
            }.filter { liveAdded.add(it.id) }
            if (fresh.isNotEmpty()) {
                localities.addAll(fresh)
                withContext(Dispatchers.IO) { appendLiveLocalities(storage, AppInfo.versionCode, fresh) }
            }
            onDone?.invoke()
            // A dense view can need more than one budget. Carry on while the map stays put, so you
            // don't have to nudge it; only for zoomed-in views, as completing a wide city view would
            // cost many MB. Not after a failure (budget left over), so it doesn't spin while offline.
            val viewLeft = cellsIn(s, w, n, e).any { it !in checkedCells }
            if (budget.left == 0 && viewLeft && fitsSiteQuery(s, w, n, e, LIVE_CONTINUE_MAX_M)) {
                delay(500)
                if (gen == liveGen && screen == Screen.LOCALITY) fetchLive(s, w, n, e, gen, results.flatMap { it.pending })
            }
        }
    }

    // ---- co-observer picker (#128) ----
    fun openCoObs() { screen = Screen.COOBS }

    /** Set the party straight from the list header (#176), reusing the picker: it edits the draft's
     *  names, so seed those with the party and write them back on the way out. Safe because there's
     *  no observation in progress while you're on the list. */
    fun editParty() {
        editingParty = true
        dCoObs.clear(); dCoObs.addAll(party)
        screen = Screen.COOBS
    }
    private var editingParty = false

    fun closeCoObs() {
        if (!editingParty) { screen = Screen.DETAIL; return }
        editingParty = false
        storeParty(dCoObs.toList())
        bumpCoObsUses(dCoObs)   // a name typed here should feed the autocomplete, like a save does
        resetDraft()
        screen = Screen.LIST
    }

    /** Bump the name register so names you use often surface first in the picker. */
    private fun bumpCoObsUses(names: List<String>) {
        if (names.isEmpty()) return
        names.forEach { coObsUses[it] = (coObsUses[it] ?: 0) + 1 }
        saveCoObsUses(storage, coObsUses)
    }

    // ---- settings (#155: species-name languages) ----
    fun openSettings() { screen = Screen.SETTINGS }
    fun closeSettings() { screen = Screen.LIST }

    // ---- "Synk mine lokaliteter" (pull the user's own privates from Artsobservasjoner) ----
    // The login screen, opened from the picker; back there, with the draft intact.
    fun openSync() { screen = Screen.SYNC }

    // Logging in from the export screen returns there, not to the picker.
    private var loginForExport = false
    fun logInForExport() {
        loginForExport = true
        showExport = false
        screen = Screen.SYNC
    }

    fun closeSync(loggedIn: Boolean = false) {
        checkSession()
        if (loginForExport) {
            loginForExport = false
            screen = Screen.LIST
            showExport = true
            if (loggedIn) updateResult { null } // the button now says what's left to send
            checkExportLogin()
            return
        }
        screen = Screen.LOCALITY
        if (loggedIn) {
            checkedCells.clear()   // fetched logged out, so possibly truncated
            updateLocalities()
        }
    }

    /** When the Artsobservasjoner session ends (epoch ms), or null when logged out or not yet known. */
    private var sessionEnd by mutableStateOf<Long?>(null)
    val loggedIn get() = (sessionEnd ?: 0L) > nowMs()

    fun checkSession() { viewModelScope.launch { sessionEnd = fetchSessionEnd(platform) } }

    fun logOut() {
        endSession()
        platform.toast(Strings.Sync.loggedOut)
    }

    /** "Logg ut", and the way out of a session the site no longer accepts. */
    private fun endSession() {
        platform.clearCookies()
        sessionEnd = null
    }

    /** Whether your own localities are being fetched (the picker footer's spinner). */
    var mySitesBusy by mutableStateOf(false)
        private set

    // Private ids seen on the map that ByUser didn't list: other people's sites. Kept for the
    // process, so they don't set off a fetch on every settle.
    private val notMine = HashSet<String>()

    /** "Oppdater private lokaliteter": your own localities (everywhere), and the public ones in the
     *  picker's view again, even if checked recently. The toast is about your own only. */
    fun updateLocalities() {
        if (mySitesBusy) return
        mySitesBusy = true
        val view = lastView
        viewModelScope.launch {
            val publicDone = CompletableDeferred<Unit>()  // the spinner waits for both
            if (view != null && localitiesLoaded) {
                val (s, w, n, e) = view
                checkedCells.keys.removeAll(cellsIn(s, w, n, e).toSet())
                fetchLive(s, w, n, e, ++liveGen, null) { publicDone.complete(Unit) }
            } else publicDone.complete(Unit)
            var failed: HttpResult? = null
            val diff = fetchMySites(platform) { failed = it }?.let { runCatching { applyMySites(it) }.getOrNull() }
            publicDone.await()
            mySitesBusy = false
            if (failed?.rejected == true) endSession()
            platform.toast(failed?.let(Strings.Sync::failed)
                ?: diff?.let(Strings.Sync::updated) ?: Strings.Sync.error, long = true)
        }
    }

    /** Fetch your own localities when the map saw private ones we don't know ([seen]). No toast:
     *  a new one shows up on the map. */
    private fun refreshMySitesQuietly(seen: List<String>) {
        if (mySitesBusy) return
        mySitesBusy = true
        viewModelScope.launch {
            val sites = fetchMySites(platform) { if (it.rejected) endSession() }
            mySitesBusy = false
            if (sites == null) return@launch
            val ids = sites.mapTo(HashSet()) { it.id }
            notMine += seen.filter { it !in ids }
            val _ = runCatching { applyMySites(sites) }
        }
    }

    /** Replace the user's own (mine) localities with a freshly synced set, persist, and re-pick
     *  the nearest. Public localities and in-progress new spots are left untouched. Returns what
     *  changed versus the previous set, for the sync confirmation. */
    fun applyMySites(sites: List<Locality>): SyncDiff {
        val diff = diffMySites(localities.filter { it.mine }, sites)
        localities.removeAll { it.mine }
        localities.addAll(sites)
        saveMyLocalities(storage, sites)
        nearestFix = null   // invalidate the fix-keyed memo so nearest() rescans
        return diff
    }

    /** Place a brand-new spot (panned-to map centre + chosen radius + name) on the picker map, where
     *  you then tap it to pick it. It exports with coordinates, which mints the locality on
     *  Artsobservasjoner. The name is optional: blank gets a placeholder you can rename later on
     *  the website. */
    fun createNewLocality(lat: Double, lon: Double, radiusM: Int, name: String): Locality {
        val finalName = name.trim().ifBlank { "Ny lokalitet" }
        // Stamp the surrounding kommune now (localities are loaded - you just placed it on the map),
        // so its observations export under the right kommune without a later lookup.
        val loc = Locality("", finalName, "", nearestKommune(lat, lon, localities), lat, lon, 0,
            radiusM.toDouble(), public = false, newLoc = true)
        addNewLocality(loc)        // make it immediately selectable for further observations
        return loc
    }

    /** Add the brand-new spots [ns] were saved at to the pickable list. */
    private fun addNewLocalitiesOf(ns: List<Note>) {
        for (n in ns) if (n.newLoc && n.locName.isNotBlank())
            addNewLocality(Locality("", n.locName, "", n.kommune, n.lat, n.lon, 0,
                n.locRadius.toDouble(), public = false, newLoc = true))
    }

    /** Add a brand-new spot to the pickable list (deduped by name + position). */
    private fun addNewLocality(loc: Locality) {
        if (localities.none { it.newLoc && it.lokalitet == loc.lokalitet && it.lat == loc.lat && it.lon == loc.lon })
            localities.add(loc)
    }

    fun setCount(n: Int) { dCount = if (n < 1) UNKNOWN_COUNT else n }

    fun save() {
        if (batchEditing) { commitBatchEdit(); return }
        // An edit overwrites the old values with nowhere to get them back from, so offer the same
        // undo a batch edit does (#177) - but only when the save actually changed something.
        val before = if (isEditing) notes.firstOrNull { it.id == editingId } else null
        commitDraft()
        if (before != null && notes.any { it.id == before.id && it != before }) setUndo(Undoable.Edited(listOf(before)))
        before?.let { b -> notes.firstOrNull { it.id == b.id }?.let { noticeEdit(b, it) } }
        resetDraft()
        screen = Screen.LIST
    }

    // Users didn't discover marking, so batch edit went unused. When they make the same change to a
    // second note in a row, explain it once.
    var showBatchTip by mutableStateOf(false); private set
    private var lastEdit: NoteEdit? = null

    private fun noticeEdit(before: Note, after: Note) {
        val edit = NoteEdit(after.id, batchableChanges(before, after))
        if (edit.changes.isEmpty()) return
        if (repeatsEdit(lastEdit, edit) && !storage.exists(BATCH_TIP_SEEN)) showBatchTip = true
        lastEdit = edit
    }

    fun dismissBatchTip() {
        showBatchTip = false
        storage.write(BATCH_TIP_SEEN, "")
    }

    // ---- Batch edit via the editor (#120) ----
    // Seeded values to diff the draft against on save, so only changed fields are written. A field
    // the selection agrees on is seeded to that shared value; a field they differ on is seeded blank
    // (the editor then shows a preview of the mix). locKey is the shared locality's identity, or null.
    private data class BatchBaseline(
        val species: String, val latin: String, val count: Int,
        val age: String, val sex: String, val activity: String,
        val locKey: String?, val time: Long, val endTime: Long?, val coObs: List<String>,
        val hideUntil: Long?,
    )
    private var batchBaseline: BatchBaseline? = null
    private fun Locality.key() = "$lokalitet|$lat|$lon"
    private fun Note.locKey() = "$locName|$lat|$lon"

    /** Enter the editor to change the whole selection at once: seed the draft with shared values
     *  (blank where the notes differ), remember the seed, and open DETAIL in batch mode. */
    fun startBatchEdit() {
        val sel = notes.filter { it.id in selected }
        if (sel.isEmpty()) return
        // One note marked: there's nothing to batch - open the ordinary "Endre observasjon" editor.
        if (sel.size == 1) { editNote(sel.first()); return }
        fun <T> shared(f: (Note) -> T): T? = sel.map(f).distinct().singleOrNull()
        editingId = null; changingSpecies = false; fromCopy = false
        val latin = shared { it.latin }
        dSpecies = if (latin != null) sel.first().species else ""
        dLatin = latin ?: ""
        dCount = shared { it.count } ?: UNKNOWN_COUNT
        dAge = shared { it.age } ?: ""
        dSex = shared { it.sex } ?: ""
        dAct = shared { it.activity } ?: ""
        dPub = ""; dPriv = ""; dUncertain = false
        dCoObs.clear(); dCoObs.addAll(shared { it.coObservers } ?: emptyList())
        val locKey = shared { it.locKey() }
        dLoc = if (locKey != null) sel.first().let { n ->
            localities.firstOrNull { it.lokalitet == n.locName && it.lat == n.lat && it.lon == n.lon }
                ?: Locality(n.locId, n.locName, "", n.kommune, n.lat, n.lon, 0, 0.0)
        } else null
        dTime = shared { it.time } ?: 0L
        dEndTime = shared { it.endTime }
        dTimeUnknown = false   // batch edit doesn't touch the no-time flag; keep the checkbox off
        dHideUntil = shared { it.hideUntil }; dLinked = false

        batchBaseline = BatchBaseline(dSpecies, dLatin, dCount, dAge, dSex, dAct, locKey, dTime, dEndTime, dCoObs.toList(), dHideUntil)
        batchEditing = true
        screen = Screen.DETAIL
    }

    /** Apply only the fields the user actually changed (draft vs the seeded baseline) to every marked
     *  note, then return to the list with the marks dropped (#177) - the edit is done, and leaving
     *  them marked invited a second edit of the same notes by accident. */
    /** The fields the batch draft changed from its seed; the rest stay null (untouched). */
    private fun batchChange(): BatchChange {
        val b = batchBaseline
        return BatchChange(
            species = if (dLatin.isNotBlank() && (dLatin != b?.latin || dSpecies != b.species)) SpeciesPick(dSpecies, dLatin) else null,
            count = if (dCount != b?.count) dCount else null,
            age = if (dAge != b?.age) dAge else null,
            sex = if (dSex != b?.sex) dSex else null,
            activity = if (dAct != b?.activity) dAct else null,
            locality = dLoc?.takeIf { it.key() != b?.locKey },
            time = if (dTime > 0 && (dTime != b?.time || dEndTime != b.endTime)) BatchTime(dTime, dEndTime) else null,
            coObservers = dCoObs.toList().takeIf { it != b?.coObs },
            // A cleared date is a real change, so wrap it - see BatchHide. When the selection
            // *disagrees* the seed is blank like the baseline, so clearing them all can't be
            // expressed; setting a date works either way.
            hideUntil = if (dHideUntil != b?.hideUntil) BatchHide(dHideUntil) else null,
        )
    }

    private fun commitBatchEdit() {
        val change = batchChange()
        batchApply(change)
        // Bump the name register like a single-note save would, so a name typed here feeds the
        // autocomplete next time, and re-point the party if the batch covered the newest note.
        change.coObservers?.let { bumpCoObsUses(it); syncPartyToNewest() }
        cancelBatchEdit()   // leaves batch mode + resets the draft
        clearSelection()
    }

    /** Leave batch edit without applying (the ✕ / Back), back to the list with the marks intact. */
    fun cancelBatchEdit() {
        batchEditing = false; batchBaseline = null
        resetDraft()
        screen = Screen.LIST
    }

    /** Persist the current draft as a note (insert when adding, replace when editing) without
     *  touching navigation or the draft, so both [save] and [copyAsNew] share one store path. */
    private fun commitDraft() {
        val loc = dLoc ?: nearest()   // fall back to GPS-nearest if not picked yet
        val n = Note(
            // id is the stable key; bump past any same-millisecond collision so it stays unique.
            id = editingId ?: run {
                var id = dTime.takeIf { it > 0 } ?: nowMs()
                while (notes.any { it.id == id }) id++
                id
            },
            time = dTime.takeIf { it > 0 } ?: nowMs(),
            endTime = dEndTime,
            timeUnknown = dTimeUnknown,
            species = dSpecies, latin = dLatin, count = dCount,
            age = dAge, activity = dAct, sex = dSex,
            publicComment = dPub, privateComment = dPriv,
            locName = loc?.lokalitet ?: "", locFull = "",
            lat = loc?.lat ?: 0.0, lon = loc?.lon ?: 0.0,
            newLoc = loc?.newLoc == true, locRadius = if (loc?.newLoc == true) loc.radius.toInt() else 0,
            uncertain = dUncertain, coObservers = dCoObs.toList(), kommune = loc?.kommune ?: "",
            locId = loc?.id ?: "",
            hideUntil = dHideUntil,
            // An edit keeps the upload mark: the edit doesn't reach Artsobservasjoner, and a re-upload
            // would duplicate the sighting.
            sightingId = if (isEditing) notes.firstOrNull { it.id == editingId }?.sightingId else null,
        )
        if (isEditing) {
            val i = notes.indexOfFirst { it.id == n.id }
            if (i >= 0) {
                // Moving an edit to another day lands it in a different day-group - maybe a new one
                // at the top (e.g. today) that's off-screen - so scroll to reveal it, as for a new obs.
                if (exportDate(notes[i].time) != exportDate(n.time)) scrollToNoteId = n.id
                notes[i] = n
            } else notes.add(0, n)
        } else { notes.add(0, n); scrollToNoteId = n.id }
        if (loc != null && !isEditing) { lastUsedLoc = loc; lastUsedFix = fix }   // stick it for the next obs
        if (dAct.isNotBlank()) {
            actUses[dAct] = (actUses[dAct] ?: 0) + 1
            saveActUses(storage, actUses)
        }
        bumpCoObsUses(dCoObs)
        syncPartyToNewest()
        persist()
    }

    fun delete() {
        editingId?.let { id -> archive(notes.filter { it.id == id }) }
        screen = Screen.LIST
    }

    // Export is all-at-once: copy every note and paste in one go. A per-kommune flow was dropped on
    // purpose - scoping the form to a kommune only matters to disambiguate a name shared across
    // kommuner, and a single-kommune batch can already be scoped via the import hint. Running
    // without it will show how often that conflict actually bites (fylke scope is a site-side fallback).
    // Which notes the open export covers: null = every note (the top-strip button); a set of ids =
    // just those marked (the selection-mode Eksporter, #120). The scope is a snapshot taken at open,
    // so it survives a later selection change - and the marks stay put, so backing out of export
    // lands you back in selection mode where you left it.
    private var exportScope by mutableStateOf<List<Long>?>(null)
    fun openExport() { exportScope = null; openExportScreen() }
    fun exportSelected() { exportScope = selected.toList(); openExportScreen() }
    private fun openExportScreen() {
        // A new visit, unless an upload from the last one still runs.
        if (upload !is UploadState.Running) { upload = UploadState.Idle; sentThisVisit.clear(); skippedThisVisit.clear() }
        // The export screen marks its own notes to fix; the list gets its marks back on leaving.
        listMarks = selected.toList()
        clearSelection()
        textExport = false
        showExport = true
        checkExportLogin()
    }

    /** The notes (by id) sent during this visit to the export screen, so a retry or "Eksporter
     *  resten" doesn't send them twice. Forgotten on leaving: the next export sends what it's asked to. */
    val sentThisVisit = mutableStateListOf<Long>()

    /** The notes with errors that "Eksporter resten" left out on this visit, so the export screen
     *  stops listing them; a note the site rejects while sending is still listed. */
    val skippedThisVisit = mutableStateListOf<Long>()
    private fun exportLeft(): List<Note> = exportNotes().filter { it.id !in sentThisVisit }

    /** The export screen offers "Logg inn" instead of exporting: no login, or the site refused it. */
    var exportNeedsLogin by mutableStateOf(false); private set
    private fun checkExportLogin() { viewModelScope.launch { exportNeedsLogin = loginRefused(platform) } }
    private var listMarks: List<Long> = emptyList()

    /** The text export (copy, paste into the site's import page): no login in the app, and no checks,
     *  so the site reports any problems. Back returns to the export screen. */
    var textExport by mutableStateOf(false); private set
    fun openTextExport() { textExport = true }
    fun closeTextExport() { textExport = false }

    fun closeExport() {
        showExport = false
        setSelection(listMarks.filter { id -> notes.any { it.id == id } })
        // A running upload carries on, and its result shows if the screen is opened again.
        if (upload is UploadState.Finished) upload = UploadState.Idle
    }

    var upload by mutableStateOf<UploadState>(UploadState.Idle); private set
    private val taxonIds by lazy { loadTaxonIds(storage) }

    // The notes opened from the upload screen's problem list, as they were when opened.
    private var fixingForUpload: Map<Long, Note>? = null

    /** Open [n] in the editor from the upload screen's problem list. Leaving the editor returns there. */
    fun fixForUpload(n: Note) {
        fixingForUpload = mapOf(n.id to n)
        showExport = false
        editNote(n)
    }

    /** Edit the notes marked in the upload screen's problem list, all at once. Leaving returns there. */
    fun fixMarkedForUpload() {
        fixingForUpload = notes.filter { it.id in selected }.associateBy { it.id }
        showExport = false
        startBatchEdit()
    }

    private fun returnToUpload(before: Map<Long, Note>) {
        fixingForUpload = null
        showExport = true
        // Only the changed ones: a check only the site runs would let an unchanged note through.
        before.forEach { (id, n) -> if (notes.firstOrNull { it.id == id } != n) recheckProblem(id) }
    }

    // A note leaves the problem list once it passes the local checks (the next upload checks the
    // rest again). Still failing, it stays, with the reason it fails for now.
    private fun recheckProblem(id: Long) {
        val n = notes.firstOrNull { it.id == id }
        val problem = n?.let { localProblem(it, nowMs()) { s -> s in coObsUsers } } // null too when deleted in the editor
        if (problem == null) dropProblem(id)
        else updateResult { r -> if (r is UploadResult.Blocked) UploadResult.Blocked(r.problems + (id to problem)) else r }
    }

    private fun dropProblem(id: Long) = updateResult { r ->
        when (r) {
            is UploadResult.Blocked -> UploadResult.Blocked(r.problems - id).takeIf { it.problems.isNotEmpty() }
            is UploadResult.Done -> r.copy(failed = r.failed - id)
            is UploadResult.NotStarted -> r
        }
    }

    /** Change a finished upload's result; null clears it. */
    private fun updateResult(f: (UploadResult) -> UploadResult?) {
        val s = upload
        if (s is UploadState.Finished) upload = f(s.result)?.let(UploadState::Finished) ?: UploadState.Idle
    }

    /** The unsent notes listed as needing a fix, by id, with why. "Eksporter resten" skips them. Not
     *  the ones deleted since, which an undo brings back. */
    fun exportProblems(): Map<Long, String> {
        val problems = when (val r = (upload as? UploadState.Finished)?.result) {
            is UploadResult.Blocked -> r.problems
            is UploadResult.Done -> r.failed
            is UploadResult.NotStarted, null -> return emptyMap()
        }
        val left = exportLeft().mapTo(HashSet()) { it.id }
        return problems.filterKeys { it in left }
    }

    fun uploadExported() {
        if (upload is UploadState.Running) return
        val skipped = exportProblems()
        val left = exportLeft()
        val todo = left.filter { it.id !in skipped }.sortedBy { it.time }
        upload = UploadState.Running(exportNotes().size - left.size, skipped.size)
        skippedThisVisit += skipped.keys.filter { it !in skippedThisVisit }
        viewModelScope.launch {
            val onSending = { upload = (upload as? UploadState.Running)?.copy(sending = true) ?: upload }
            val r = uploadNotes(platform, todo, taxonIds, coObsUsers.toMap(), onSending) { n, sightingId ->
                sentThisVisit += n.id
                val i = notes.indexOfFirst { it.id == n.id }
                if (i >= 0) { notes[i] = notes[i].copy(sightingId = sightingId); persist() }
            }
            // The skipped notes still need fixing, so they stay listed.
            upload = UploadState.Finished(
                if (skipped.isEmpty()) r else when (r) {
                    is UploadResult.Blocked -> UploadResult.Blocked(skipped + r.problems)
                    is UploadResult.Done -> r.copy(failed = skipped + r.failed)
                    is UploadResult.NotStarted -> UploadResult.Done(0, skipped, r.why)
                },
            )
            val why = (r as? UploadResult.NotStarted)?.why ?: (r as? UploadResult.Done)?.stopped
            if (why == Interruption.LoggedOut) exportNeedsLogin = true
            checkSession()
        }
    }

    /** The notes the current export covers - the marked ones when exporting a selection, else all.
     *  Copied, not the live list: [clearExported] hands the result to [archive], which then removes
     *  those notes - aliasing would empty the undo payload, so the snackbar claimed "Sletta 0". */
    fun exportNotes(): List<Note> = exportScope?.let { ids -> notes.filter { it.id in ids } } ?: notes.toList()

    /** True when the open export is scoped to a selection (vs the whole list) - drives the clear
     *  step's wording so it never claims to wipe "alle observasjoner" when it only clears a subset. */
    fun exportIsSelection(): Boolean = exportScope != null

    /** Clear the exported notes - after they've been imported and published. Only the notes sent on
     *  this visit, so it never deletes a note that isn't on the site.
     *  Undoable like the other deletes (#122), so a mis-tap recovers. */
    fun clearExported() {
        archive(exportNotes().filter { it.id in sentThisVisit })
        clearSelection()  // the exported notes are gone; leave selection mode too
    }

    /** Delete every note in the text export: all of them reach «Kontroller funn», and any problems
     *  are fixed there. Undoable like [clearExported]. */
    fun clearTextExported() {
        archive(exportNotes())
        clearSelection()
    }

    private fun persist() {
        saveNotes(storage, notes)
    }

    // ---- the draft file (#201) ----
    // Android may kill the app in the background, as while you take a photo, and the draft lives
    // only here. So keep it in a file, and reopen the editor with it at the next launch. Last in the
    // class, so every property it touches is set up first.
    init { loadDraft(storage)?.let(::restoreDraft) }

    /** Keep the draft file up to date until cancelled. The UI runs it, not [viewModelScope]: the
     *  snapshot observer holds this view model, and tests build many that are never cleared. */
    suspend fun keepDraftSaved() {
        snapshotFlow { openDraft() }.collectLatest { d ->
            if (d != null) delay(500)   // write once typing pauses; a closed editor clears it at once
            saveDraft(storage, d)
        }
    }

    /** The editor's draft, or null when the editor isn't open. */
    private fun openDraft(): Draft? {
        if (screen !in DRAFT_SCREENS || editingParty || pickingCurrent || loginForExport) return null
        val kind = when {
            batchEditing -> DraftKind.Batch(selected.toList())
            editingId != null -> DraftKind.Edit(editingId ?: return null)
            dSpecies.isNotEmpty() -> DraftKind.New(fromCopy)
            else -> return null   // a new observation before its species is picked
        }
        val loc = dLoc
        val note = Note(
            id = 0, time = dTime, endTime = dEndTime, timeUnknown = dTimeUnknown,
            species = dSpecies, latin = dLatin, count = dCount, age = dAge, activity = dAct, sex = dSex,
            publicComment = dPub, privateComment = dPriv,
            locName = loc?.lokalitet ?: "", locFull = "", lat = loc?.lat ?: 0.0, lon = loc?.lon ?: 0.0,
            newLoc = loc?.newLoc == true, locRadius = if (loc?.newLoc == true) loc.radius.toInt() else 0,
            uncertain = dUncertain, coObservers = dCoObs.toList(), kommune = loc?.kommune ?: "",
            locId = loc?.id ?: "", hideUntil = dHideUntil,
        )
        return Draft(kind, note, hasLoc = loc != null)
    }

    private fun restoreDraft(d: Draft) {
        when (val k = d.kind) {
            is DraftKind.New -> { resetDraft(); fromCopy = k.fromCopy }
            is DraftKind.Edit -> editNote(notes.firstOrNull { it.id == k.id } ?: return)
            is DraftKind.Batch -> {
                if (k.ids.size < 2 || k.ids.any { id -> notes.none { it.id == id } }) return
                selected.addAll(k.ids)
                startBatchEdit()   // seeds the baseline the save diffs against
            }
        }
        val n = d.note
        dSpecies = n.species; dLatin = n.latin; dCount = n.count
        dAge = n.age; dAct = n.activity; dSex = n.sex
        dPub = n.publicComment; dPriv = n.privateComment
        dTime = n.time; dEndTime = n.endTime; dTimeUnknown = n.timeUnknown; dUncertain = n.uncertain
        dCoObs.clear(); dCoObs.addAll(n.coObservers)
        dHideUntil = n.hideUntil
        dLoc = d.locality()
        screen = Screen.DETAIL
    }

    private companion object {
        // The editor and the screens it opens.
        val DRAFT_SCREENS = setOf(Screen.SEARCH, Screen.DETAIL, Screen.LOCALITY, Screen.COOBS, Screen.SYNC)
    }
}
