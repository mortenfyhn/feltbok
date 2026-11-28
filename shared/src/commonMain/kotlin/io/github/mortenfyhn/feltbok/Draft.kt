package io.github.mortenfyhn.feltbok

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

// The editor's open draft, kept in a file so it survives Android killing the app in the
// background, as it may while you take a photo (#201).

/** What the draft will do when saved. */
sealed interface DraftKind {
    data class New(val fromCopy: Boolean) : DraftKind
    data class Edit(val id: Long) : DraftKind
    data class Batch(val ids: List<Long>) : DraftKind
}

/** The draft's fields, as a [Note] (its id unused). [hasLoc] is false when no locality is set: a
 *  new note before the GPS settles, or a batch edit over notes at different localities. */
data class Draft(val kind: DraftKind, val note: Note, val hasLoc: Boolean)

/** The locality a draft's note was saved with. Only the fields a note keeps. */
fun Draft.locality(): Locality? = if (!hasLoc) null else with(note) {
    Locality(locId, locName, "", kommune, lat, lon, 0, locRadius.toDouble(), newLoc = newLoc)
}

private const val DRAFT = "draft.json"

fun draftJson(d: Draft): String = buildJsonObject {
    when (val k = d.kind) {
        is DraftKind.New -> { put("kind", "new"); put("fromCopy", k.fromCopy) }
        is DraftKind.Edit -> { put("kind", "edit"); put("id", k.id) }
        is DraftKind.Batch -> { put("kind", "batch"); put("ids", JsonArray(k.ids.map(::JsonPrimitive))) }
    }
    put("note", noteToJson(d.note))
    put("hasLoc", d.hasLoc)
}.toString()

/** The draft in [text], or null when it doesn't load: a lost draft is better than a crash at every
 *  launch. */
fun parseDraft(text: String): Draft? = runCatching {
    val o = parseJson(text).jsonObject
    val kind = when (o.getString("kind")) {
        "new" -> DraftKind.New(o.optBoolean("fromCopy"))
        "edit" -> DraftKind.Edit(o.getLong("id"))
        "batch" -> DraftKind.Batch(o.getValue("ids").jsonArray.map { it.jsonPrimitive.long })
        else -> return null
    }
    Draft(kind, noteFromJson(o.getValue("note").jsonObject), o.optBoolean("hasLoc"))
}.getOrNull()

fun loadDraft(storage: Storage): Draft? = storage.read(DRAFT)?.let(::parseDraft)

/** Write [d], or delete the file when there's no draft. */
fun saveDraft(storage: Storage, d: Draft?) {
    if (d == null) storage.delete(DRAFT) else storage.write(DRAFT, draftJson(d))
}
