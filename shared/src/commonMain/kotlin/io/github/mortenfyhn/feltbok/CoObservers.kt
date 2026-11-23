package io.github.mortenfyhn.feltbok

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Pure, Android-free logic behind co-observer support (#128), kept out of [MainViewModel] so it can
 * be unit-tested (see CoObserversTest). The sticky "følget mitt" party itself lives in
 * [MainViewModel] (it needs persistence, not logic).
 */

/** A registered Artsobservasjoner user, as the co-observer search returns them. The import links a
 *  Medobservatør cell on [alias] ("brukeralias"): a bare name fails when two users share it, and the
 *  numeric user id isn't accepted at all (both found by test paste-import). */
data class AoUser(
    val name: String,
    val alias: String,
    val city: String,
    val id: Long? = null, // the upload links observers by id; null for users picked before it was kept
)

fun parseAoUsers(json: String): List<AoUser> {
    return parseJson(json).jsonArray.map { it.jsonObject }
        .map { AoUser(it.optString("name").trim(), it.optString("userAlias"), it.optString("city").trim(), it.optLong("id").takeIf { id -> id > 0 }) }
        .filter { it.name.isNotEmpty() && it.alias.isNotEmpty() }
}

/** The picker's name list: the names you've used before, unioned with whoever's on the draft right
 *  now (so a just-added free-text name shows up too), deduped. Alphabetical by surname, taken as the
 *  last word of the name shown ([name] turns a stored alias into the user's name), then by the whole
 *  name - so a long list is easy to scan and doesn't reorder as use counts change (#191). */
fun coObserverOptions(uses: Map<String, Int>, onDraft: List<String>, name: (String) -> String): List<String> =
    (uses.keys + onDraft).distinct().sortedWith(
        compareBy({ norwegianSortKey(name(it).trim().substringAfterLast(' ')) }, { norwegianSortKey(name(it)) }),
    )

/** A sort key for Norwegian alphabetical order, ignoring case: æ, ø, å after z, in that order (plain
 *  string order puts å first). ä and ö sort as æ and ø, as in Norwegian dictionaries. */
fun norwegianSortKey(s: String): String = s.lowercase().map {
    when (it) {
        'æ', 'ä' -> 'z' + 1
        'ø', 'ö' -> 'z' + 2
        'å' -> 'z' + 3
        else -> it
    }
}.joinToString("")

/** The aliases among [users] that the picker must show: to tell namesakes apart, those sharing both
 *  name and place with another listed user (case-insensitive), and the one matching what was [typed],
 *  so you can see it's the user you searched for. Where the place differs, it does the job, and a
 *  brukeralias isn't shown needlessly - it can look odd, and isn't obviously public. */
fun needsAlias(users: List<AoUser>, typed: String = ""): Set<String> =
    users.distinctBy { it.alias }.groupBy { fold(it.name.trim()) to fold(it.city.trim()) }
        .values.filter { it.size > 1 }.flatten().map { it.alias }.toSet() +
        users.filter { it.alias.equals(typed.trim(), ignoreCase = true) }.map { it.alias }

/** [names] with the typed-in [name] replaced by a user's [alias], once. */
fun linked(names: List<String>, name: String, alias: String): List<String> =
    names.map { if (it == name) alias else it }.distinct()

/** Short form for the list-screen party header (#176): the first name only. Collisions ("two Annes")
 *  are accepted - the header is one tap from the picker, which spells out the full names. */
fun shortCoObsName(name: String): String = name.trim().substringBefore(' ')
