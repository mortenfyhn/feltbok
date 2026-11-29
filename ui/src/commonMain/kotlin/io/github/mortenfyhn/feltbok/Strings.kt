package io.github.mortenfyhn.feltbok

/**
 * All user-facing chrome strings, in one place so the wording stays consistent and easy to edit.
 * Bokmål. Static text is a `const val`; text with values interpolated is a small `fun` so the
 * phrasing (and any pluralisation) lives here too.
 *
 * Deliberately NOT here: export/wire values that must match Artsobservasjoner exactly (the activity
 * options and TSV headers in Model.kt), and live diagnostics like the build/version `tech` string.
 * If i18n ever happens, this is the object to turn into per-locale implementations.
 */
object Strings {
    const val cancel = "Avbryt"
    const val back = "Tilbake"                        // header back action on screens that discard nothing
    const val findingPosition = "Finner posisjon…"   // shared by the status strip and the detail screen

    // What Android's nb-NO locale shows, minus the trailing dots ("jun.", "søn.").
    val dateNames = DateNames(
        months = listOf("jan", "feb", "mar", "apr", "mai", "jun", "jul", "aug", "sep", "okt", "nov", "des"),
        weekdays = listOf("Man", "Tir", "Ons", "Tor", "Fre", "Lør", "Søn"),
        today = Notes.today,
        yesterday = Notes.yesterday,
    )

    object Notes {
        const val empty = "Ingen observasjoner ennå"
        const val newNote = "Ny observasjon"
        const val today = "I dag"
        const val yesterday = "I går"
        const val feedback = "Gi tilbakemelding"
        const val export = "Eksporter"
        fun speciesCount(n: Int) = if (n == 1) "1 art" else "$n arter"
        const val youAreHere = "du er her"
        fun distanceAway(d: String) = "$d unna"
        const val searchingGps = "søker GPS"
        const val gpsOff = "GPS er av"
        const val noLocality = "Ingen lokalitet"
        const val gps = "GPS"
        fun gpsAccuracy(m: Int) = "(GPS ±$m m)"

        // Selection mode: long-press a note to mark it, then tap more, then delete the marked ones.
        fun selected(n: Int) = "$n markert"
        const val deleteSelected = "Slett"

        // Confirm before a multi-note delete (#156): dropping several at once is surprising, so ask
        // (a single one just deletes - the undo snackbar catches a misfire).
        fun confirmDeleteTitle(n: Int) = "Slett $n observasjoner?"
        const val edit = "Endre"
        fun editTitle(n: Int) = "Endre $n ${if (n == 1) "observasjon" else "observasjoner"}"

        // Undo snackbar shown after a delete (issue #122) or a batch edit (#120).
        fun deleted(n: Int) = "Sletta $n ${if (n == 1) "observasjon" else "observasjoner"}"
        fun edited(n: Int) = "Endra $n ${if (n == 1) "observasjon" else "observasjoner"}"
        const val undo = "Angre"

        // One-time tip after the same change to two notes in a row: marking was hard to discover.
        const val batchTipTitle = "Tips: Endre flere på en gang"
        const val batchTipText = "Trykk og hold på en observasjon for å markere den. Deretter kan du markere flere, " +
            "og trykke «Endre» for å endre alle på en gang."
        const val batchTipClose = "Lukk"
    }

    // The trash bin. Deleting never destroys a note: it moves to the bin and can be restored (#153).
    // Users see "Slett" and "Papirkurv" (#192), but the code still says "archive" (`archived`,
    // `openArchive`, archive.jsonl) from when the bin was called Arkiv. The footer link shares the title.
    object Archive {
        const val title = "Papirkurv"
        const val empty = "Papirkurven er tom"
        const val restore = "Gjenopprett"
    }

    // Credits/attribution shown by tapping the footer version (#139). CC BY 4.0 for the
    // Artsdatabanken data *requires* attribution; OSM is credited on the map but repeated here too.
    object About {
        const val title = "Om Feltbok"
        const val madeBy = "Laga av Morten F. Amundsen"
        const val dataHeader = "Data og kilder"
        const val names = "Artsnavn fra IOC World Bird List"
        const val artsdatabanken = "Rødliste fra Artsdatabanken (CC BY 4.0)"
        const val alienRisk = "Fremmedarter fra Artsdatabanken (CC BY 4.0)"
        const val artsobs = "Lokaliteter fra Artsobservasjoner"
        const val osm = "Kart © OpenStreetMap"
        const val close = "Ålreit"
        const val settings = "Innstillinger"
    }

    object Settings {
        const val title = "Innstillinger"
        const val primaryHeader = "Hovedspråk for artsnavn"
        const val secondaryHeader = "Andrespråk for artsnavn"
        const val searchSecondary = "Søk i begge språk"
        fun langLabel(lang: Lang) = when (lang) {
            Lang.NORSK -> "Norsk"
            Lang.SVENSK -> "Svensk"
            Lang.LATIN -> "Vitenskapelig"
        }
    }

    object Feedback {
        const val title = "Tilbakemelding"
        const val body = "Ta kontakt om du finner feil, lurer på noe eller har tilbakemelding:"
        const val githubIssue = "Bruk GitHub"
        const val email = "Send e-post"
        const val mailSubject = "Feltbok-tilbakemelding"
        const val mailHint = "Legg gjerne ved et skjermbilde."
    }

    object Search {
        const val placeholder = "Søk art…"
        fun add(name: String) = "Velg «$name»"
    }

    object Detail {
        const val titleNew = "Ny observasjon"
        const val titleEdit = "Endre observasjon"
        const val species = "Art"
        const val locality = "Lokalitet"
        const val count = "Antall"
        const val age = "Alder"
        const val activity = "Aktivitet"
        const val sex = "Kjønn"
        const val unspecified = "(Uspesifisert)"
        const val commentPublic = "Åpen kommentar"
        const val commentPrivate = "Privat kommentar"
        fun commentLength(n: Int, max: Int) = "$n/$max"
        const val commentDone = "Ferdig"
        const val uncertain = "Usikker artsbestemming"
        const val coObservers = "Medobs."   // short, so the names beside it get the room (#176)
        const val time = "Tid"
        const val hideUntil = "Skjul t.o.m."   // wording from the website's own field
        const val hideUntilNone = "Ikke skjul"   // the date picker's neutral button
        const val delete = "Slett"
        const val copy = "Kopier"
        const val save = "Lagre"

        // Copy commits the draft, then makes a fresh copy; confirm the silent save. Wording depends
        // on whether the commit updated an existing obs or added a new one.
        fun savedChangesToast(species: String) = "Endringer lagra ($species)"
        fun savedNewToast(species: String) = "Observasjon lagra ($species)"

        // Undo snackbar after leaving the editor without saving (#122); wording depends on whether
        // it was a new observation or edits to an existing one.
        fun discarded(wasEdit: Boolean) = if (wasEdit) "Endringer forkasta" else "Observasjon forkasta"
    }

    // The co-observer picker (#128): search/add names, alphabetical, tap to toggle onto the obs,
    // long-press to mark names for deletion (#191).
    object CoObs {
        const val title = "Medobservatører"
        fun titleCount(n: Int) = "$title ($n)"   // with anyone switched on: how many, for a big party
        const val placeholder = "Søk etter navn…"
        const val done = "Ferdig"
        const val allOff = "Ingen medobservatører" // the picker's footer: switches everyone off

        // The list-screen party header (#176) when nobody is set. "valgt" (#191): you may just not
        // have picked anyone yet, which "Ingen medobservatører" read as being alone.
        const val none = "Ingen medobservatører valgt"
        const val remove = "Slett"   // delete the marked names from the autocomplete list entirely
        fun forgot(n: Int) = "Sletta $n ${if (n == 1) "medobservatør" else "medobservatører"}"
        const val unlinked = "Må knyttes til Artsobservasjoner"
        fun linkPrompt(name: String) = "Hvilken bruker er «$name»?"
        const val searching = "Søker…"   // while the Artsobservasjoner user search runs
    }

    object Time {
        const val title = "Tid"
        const val from = "Start"
        const val to = "Slutt"
        const val now = "Nå"
        const val done = "OK"
        const val noTime = "Uten klokkeslett"
        const val endBeforeStart = "Sluttid er før starttid"
    }

    object Export {
        const val title = "Eksporter"

        // The text export: copy, then paste into the site's import page.
        const val text = "Eksporter som tekst"
        const val or = "eller"
        const val step1 = "Kopier observasjoner"
        const val copy = "Kopier"
        const val copied = "Kopiert ✓"
        const val step2 = "Åpne Artsobservasjoner"
        const val open = "Åpne"
        const val step3 = "Lim inn og importer"

        // Ends in <pasteEmphasis, semibold>, the label of the site's button.
        const val pasteBody = "Lim inn observasjonene og trykk "
        const val pasteEmphasis = "Importer"

        const val step4 = "Kontroller funn"
        const val step4Body = "Sjekk at observasjonene vises i Artsobservasjoner"
        const val step5 = "Slett i appen"
        const val step5Body = "Når alt er på plass, kan du slette observasjonene i appen"
        fun clearAll(n: Int) = "Slett alle observasjoner ($n)"
        const val clearTitle = "Slett alle observasjoner?"

        // Shown instead when the export covered only marked notes (#120): names the count so it's
        // clear the rest of the list is untouched.
        fun clearSelected(n: Int) = "Slett $n ${if (n == 1) "observasjon" else "observasjoner"}"
        fun clearSelectedTitle(n: Int) = "Slett de $n eksporterte observasjonene?"
        const val clearBody = "Sørg for alt er på plass i Artsobservasjoner!"
        const val clearConfirm = "Slett"
    }
    object Upload {
        const val info = "Eksporter alle observasjonene i lista til «Kontroller funn» på Artsobservasjoner."
        const val infoMarked = "Eksporter de markerte observasjonene til «Kontroller funn» på Artsobservasjoner."

        /** For [total] notes; [all]: the whole list, not marked notes. */
        fun button(total: Int, all: Boolean) = if (all) "Eksporter alle ($total)" else "Eksporter markerte ($total)"
        const val subsetHint = "Vil du bare eksportere noen? Marker dem i lista først."
        fun exportedOf(done: Int, total: Int) = "$done av $total eksportert"
        fun allExported(n: Int) = "✓ $n av $n eksportert"

        fun clearExported(n: Int) = "Slett eksporterte observasjoner fra appen\u00A0($n)"
        fun rest(n: Int) = "Eksporter resten ($n)"
        const val logInFirst = "Logg inn på Artsobservasjoner for å eksportere."
        fun blocked(n: Int) = if (n == 1) "1 observasjon må rettes før eksport" else "$n observasjoner må rettes før eksport"
        const val logIn = "Logg inn"
        const val openReview = "Åpne «Kontroller funn»"

        // The old site's review page: most users still prefer it to the new site's.
        const val reviewUrl = "https://www.artsobservasjoner.no/ReviewSighting"

        // Error and status lines end without a full stop, like the toasts; explanatory sentences keep it.
        const val unknownSpecies = "Arten finnes ikke på Artsobservasjoner"

        /** [value] is an age, sex or activity; [group] the species group, as the site names it. */
        fun notForGroup(value: String, group: String) = "«$value» kan ikke brukes på ${group.lowercase()}"
        const val privateTooLong = "Privat kommentar er for lang (maks 254 tegn)"
        const val publicTooLong = "Åpen kommentar er for lang (maks 254 tegn)"
        fun unlinked(names: List<String>) = "${andList(names.map { "«$it»" })} må knyttes til Artsobservasjoner"
        fun unknownCoObserver(names: List<String>) =
            "${if (names.size == 1) "Brukeren" else "Brukerne"} ${andList(names)} finnes ikke på Artsobservasjoner"
        private fun andList(xs: List<String>) = if (xs.size < 2) xs.joinToString() else xs.dropLast(1).joinToString() + " og " + xs.last()

        const val oddPair = "«I par» krever partall"

        /** [p] is [n]'s problem. */
        fun problem(p: UploadProblem, n: Note) = when (p) {
            UploadProblem.NO_SITE -> "Lokaliteten finnes ikke"
            UploadProblem.UNKNOWN_AGE -> "Ugyldig alder «${n.age}»"
            UploadProblem.UNKNOWN_SEX -> "Ugyldig kjønn «${n.sex}»"
            UploadProblem.UNKNOWN_ACTIVITY -> "Ugyldig aktivitet «${n.activity}»"
            UploadProblem.ODD_PAIR -> oddPair
            UploadProblem.FUTURE -> "Datoen er i framtida"
            UploadProblem.END_BEFORE_START -> Time.endBeforeStart
        }

        fun failed(r: HttpResult) = Sync.failed(r)

        /** Why an export stopped after it had started sending. */
        fun lost(r: HttpResult) = if (r is NoAnswer && r.offline) "Mista internettilkoblinga" else failed(r)

        /** The site's own reason for refusing a note: a rule the app doesn't check, so only its words. */
        fun rejected(detail: String) = "«${detail.removePrefix("Invalid arguments: ")}»"
    }

    object Sync {
        const val login = "Logg inn"                         // the login screen's title
        const val update = "Oppdater private lokaliteter"    // the picker-map footer, logged in
        const val loginForPrivate = "Logg inn for å se private lokaliteter"  // the picker-map footer, logged out
        const val error = "Klarte ikke å hente lokaliteter"
        const val logOut = "Logg ut"                         // the picker-map footer, logged in
        const val loggedOut = "Logga ut"

        /** "Oppdater private lokaliteter" when a request to Artsobservasjoner failed. */
        fun failed(r: HttpResult) = when {
            r is NoAnswer && r.offline -> "Ingen internettilkobling"
            r is NoAnswer -> "Artsobservasjoner utilgjengelig, prøv igjen seinere"
            r.rejected -> "Innlogging utløpt, logg inn igjen"
            else -> "Artsobservasjoner utilgjengelig, prøv igjen seinere (kode ${(r as HttpResponse).status})"
        }

        /** "Oppdater private lokaliteter": the count only the first time; after that, whether anything changed. */
        fun updated(d: SyncDiff) = when {
            d.firstSync -> "Henta " + if (d.total == 1) "1 privat lokalitet" else "${d.total} private lokaliteter"
            d.changed > 0 -> "Oppdatert"
            else -> "Allerede oppdatert"
        }
    }

    object Picker {
        const val titleNew = "Ny lokalitet"
        const val titlePick = "Velg lokalitet"
        const val newButton = "＋ Ny lokalitet"
        const val followGps = "Følg GPS-posisjonen"   // the GPS button, for screen readers
        const val radiusLabel = "Radius"
        fun meters(m: Int) = "$m m"
        const val nameLabel = "Navn"
        const val namePlaceholder = "Ny lokalitet"
        const val save = "Lagre"
        fun suggestions(n: Int) = "Se navneforslag ($n)"
        const val suggestionsTitle = "Navneforslag"
    }
}
