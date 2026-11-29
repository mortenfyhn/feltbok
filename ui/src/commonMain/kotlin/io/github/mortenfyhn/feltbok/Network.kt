package io.github.mortenfyhn.feltbok

// The web lookups: the co-observer user search (#128), the live locality fetch (#173), the user's
// own localities, and place-name suggestions (#137).
// URLs and parsing live here; the HTTP GET itself is per platform ([Platform.httpGet]).

private fun HttpResult.okBody() = (this as? HttpResponse)?.takeIf { it.status in 200..299 }?.body

/** The site refused the session: only a new login helps. */
val HttpResult.rejected get() = this is HttpResponse && (status == 401 || status == 403)

private fun headers(vararg extra: Pair<String, String>) =
    mapOf("X-CSRF" to "1", "User-Agent" to "Feltbok/${AppInfo.versionName}") + extra

/** Search users by exact brukeralias, then by name (substring match, at most 15 hits). Empty on any
 *  failure - offline, or the undocumented endpoints changed - so the picker shows no hits. */
suspend fun searchAoUsers(platform: Platform, query: String): List<AoUser> {
    val base = Country.userSearchUrl ?: return emptyList()
    val json = platform.httpGet("$base?searchRequest=${uriEncode(query)}", headers(), timeoutMs = 5000).okBody()
    val byName = json?.let { runCatching { parseAoUsers(it) }.getOrNull() } ?: emptyList()
    // The name search never matches a brukeralias, so also look the query up as one, first.
    val alias = platform.httpGet("${Country.sitesHost}/core/Users/ByUserAlias?userAlias=${uriEncode(query)}", headers(), timeoutMs = 5000)
        .okBody()?.let { runCatching { parseAoUsers("[$it]") }.getOrNull() } ?: emptyList()
    return (alias + byName).distinctBy { it.alias }
}

/** ByBoundingBox rows for the box, or null on any failure (offline, endpoint changed). */
suspend fun fetchSites(platform: Platform, s: Double, w: Double, n: Double, e: Double): List<SiteRow>? {
    val base = Country.publicSitesUrl ?: return null
    val q = "MinX=$w&MinY=$s&MaxX=$e&MaxY=$n&MaxSites=$MAX_SITES&IncludePublicSites=true"
    val cookie = platform.siteCookie()
    val h = headers("Accept" to "application/json") + listOfNotNull(cookie?.let { "Cookie" to it })
    val json = platform.httpGet("$base?$q", h, timeoutMs = 10000).okBody()
    return json?.let { runCatching { siteRows(it) }.getOrNull() }
}

/** True when the site certainly won't take an export: no login, or the site refused it. Offline
 *  is not refused, so the export can still try and say what went wrong. */
suspend fun loginRefused(platform: Platform): Boolean {
    val cookie = platform.siteCookie() ?: return true
    return platform.httpGet(Country.sessionUrl, headers("Accept" to "application/json", "Cookie" to cookie), timeoutMs = 5000).rejected
}

/** When the Artsobservasjoner session ends (epoch ms), or null when logged out or offline. An
 *  expired cookie doesn't fail ByBoundingBox (you just get the anonymous answer), so this is how
 *  to tell. */
suspend fun fetchSessionEnd(platform: Platform): Long? {
    val cookie = platform.siteCookie() ?: return null
    val json = platform.httpGet(Country.sessionUrl, headers("Accept" to "application/json", "Cookie" to cookie), timeoutMs = 5000).okBody()
    val left = json?.let { runCatching { parseSessionExpiresIn(it) }.getOrNull() } ?: return null
    return nowMs() + left * 1000
}

/** The user's own private localities (ByUser, all pages), or null on any failure: logged out,
 *  offline, or the endpoint changed. [onFailed] gets a failed request; a session that /bff/user
 *  still accepts can be [rejected] here (seen on a month-old login). */
suspend fun fetchMySites(platform: Platform, onFailed: (HttpResult) -> Unit = {}): List<Locality>? {
    val cookie = platform.siteCookie() ?: return null
    val h = headers("Accept" to "application/json", "Cookie" to cookie)
    val out = ArrayList<Locality>()
    var page = 1
    var total = 1
    while (page <= total) {
        val res = platform.httpGet("${Country.mySitesUrl}?pageSize=100&pageNumber=$page", h, timeoutMs = 10000)
        val json = res.okBody() ?: return null.also { onFailed(res) }
        runCatching { out += parseMySites(json); total = parseTotalPages(json) }.getOrElse { return null }
        page++
    }
    return out
}

/** Ranked place names near a point, for naming a new locality (#137). Empty on any failure. */
suspend fun fetchPlaceNames(platform: Platform, lat: Double, lon: Double): List<PlaceSuggestion> {
    val url = "https://api.kartverket.no/stedsnavn/v1/punkt?nord=$lat&ost=$lon&koordsys=4258&utkoordsys=4258" +
        "&radius=$PLACE_NAME_RADIUS_M&treffPerSide=500&side=1"
    val json = platform.httpGet(url, mapOf("User-Agent" to "Feltbok/${AppInfo.versionName}"), timeoutMs = 5000).okBody()
    return json?.let { runCatching { rankPlaceNames(parsePlaceNames(it)) }.getOrNull() } ?: emptyList()
}

/** Why an upload didn't start, or stopped before the last note. */
sealed interface Interruption {
    /** Only a new login helps. */
    data object LoggedOut : Interruption

    /** Offline, or the site didn't answer: try again. */
    data class Failed(val reason: String) : Interruption
}

/** How an upload ended. [Blocked] and [NotStarted] sent nothing. */
sealed interface UploadResult {
    data class NotStarted(val why: Interruption) : UploadResult

    /** Nothing sent: these notes (by id) need fixing first. */
    data class Blocked(val problems: Map<Long, String>) : UploadResult

    /** Sent; [failed] (by id) are the notes the server refused. [stopped] says why it stopped early. */
    data class Done(val sent: Int, val failed: Map<Long, String>, val stopped: Interruption? = null) : UploadResult
}

/** Where the export screen's upload is. One value, so the screen can't see a half-updated state. */
sealed interface UploadState {
    data object Idle : UploadState

    /** [sentBefore]: how many of the export's notes were sent when it started, and [skipped]: how many
     *  it left out as needing a fix, so the button keeps its label. [sending]: past the checks. */
    data class Running(val sentBefore: Int, val skipped: Int, val sending: Boolean = false) : UploadState
    data class Finished(val result: UploadResult) : UploadState
}

/** Why [n] can't be exported, from what the app knows without asking the site. [isUser] tells a
 *  co-observer picked from the user search from a name typed in before, which must be linked. */
fun localProblem(n: Note, now: Long, isUser: (String) -> Boolean): String? =
    uploadProblem(n, now)?.let { Strings.Upload.problem(it, n) }
        ?: n.coObservers.filterNot(isUser).takeIf { it.isNotEmpty() }?.let(Strings.Upload::unlinked)

/** Uploads [notes] to the review page (POST /core/Sightings), one by one. Everything that can be checked is checked first, so a problem blocks the whole
 *  upload before anything is sent. [taxonIds] are the bundled taxon ids by scientific name. [users] are the
 *  co-observers picked from the user search, by brukeralias; anyone else on a note was typed in
 *  before co-observers had to be users, and blocks the note until linked. Ids missing from either are looked up. [onSent] gets each uploaded
 *  note and its sighting id as it lands, for the caller to keep. */
suspend fun uploadNotes(
    platform: Platform,
    notes: List<Note>,
    taxonIds: Map<String, Long>,
    users: Map<String, AoUser>,
    onSending: () -> Unit = {},
    onSent: (Note, Long) -> Unit,
): UploadResult {
    val cookie = platform.siteCookie() ?: return UploadResult.NotStarted(Interruption.LoggedOut)
    // Asks for the site's rejection reasons in Norwegian, if it has them.
    val h = headers("Accept" to "application/json", "Cookie" to cookie, "Accept-Language" to "nb-NO,nb;q=0.9,no;q=0.8")
    val get = suspend { url: String -> platform.httpGet(url, h, timeoutMs = 10000) }
    val session = get(Country.sessionUrl)
    val me = session.okBody()?.let(::parseUserId)
        ?: return UploadResult.NotStarted(if (session.rejected) Interruption.LoggedOut else Interruption.Failed(Strings.Upload.failed(session)))

    val now = nowMs()
    val problems = LinkedHashMap<Long, String>()
    notes.forEach { n -> localProblem(n, now) { it in users }?.let { problems[n.id] = it } }
    // Look up what the notes refer to. A lookup that gets no answer stops here; one that answers
    // "not found" is the note's problem. A note that passes gets its request body.
    val taxa = HashMap<String, Long?>(taxonIds)
    val typedTaxa = HashMap<String, TypedTaxon?>() // by the name a species was typed in as (#144)
    var groupLists: Map<Int, GroupLists>? = null // fetched once, when a typed non-bird needs it
    val userIds = HashMap<String, Long?>(users.mapNotNull { (alias, u) -> u.id?.let { alias to it } }.toMap())
    val bodies = ArrayList<Pair<Note, String>>()
    for (n in notes.filter { it.id !in problems }) {
        val typed = n.latin.isBlank()
        if (typed && n.species !in typedTaxa) {
            val r = get("${Country.sitesHost}/core/TaxonName/Search?search=${uriEncode(n.species.trim())}&includeSubSpecies=true")
            if (r !is HttpResponse) return UploadResult.NotStarted(Interruption.Failed(Strings.Upload.failed(r)))
            typedTaxa[n.species] = r.okBody()?.let { parseTaxonByName(it, n.species) }
        } else if (!typed && n.latin !in taxa) {
            val r = get("${Country.sitesHost}/core/TaxonName/Search?search=${uriEncode(n.latin)}&includeSubSpecies=true")
            if (r !is HttpResponse) return UploadResult.NotStarted(Interruption.Failed(Strings.Upload.failed(r)))
            taxa[n.latin] = r.okBody()?.let { parseTaxonId(it, n.latin) }
        }
        for (alias in n.coObservers.filter { it !in userIds }) {
            val r = get("${Country.sitesHost}/core/Users/ByUserAlias?userAlias=${uriEncode(alias)}")
            if (r !is HttpResponse) return UploadResult.NotStarted(Interruption.Failed(Strings.Upload.failed(r)))
            userIds[alias] = r.okBody()?.let(::parseId)
        }
        val taxon = if (typed) typedTaxa[n.species]?.id else taxa[n.latin]
        // The app's options are the birds'; another species group allows only some of them.
        val group = typedTaxa[n.species]?.groupId?.takeIf { typed && it != BIRDS }
        if (group != null && groupLists == null && (n.age.isNotEmpty() || n.sex.isNotEmpty() || n.activity.isNotEmpty())) {
            val r = get(Country.groupListsUrl)
            if (r !is HttpResponse) return UploadResult.NotStarted(Interruption.Failed(Strings.Upload.failed(r)))
            groupLists = r.okBody()?.let { runCatching { parseGroupLists(it) }.getOrNull() }.orEmpty()
        }
        // A group the lists lack is left to the site.
        val lists = group?.let { groupLists?.get(it) }
        val unfit = lists?.let { unfitOption(n, it) }
        val missing = n.coObservers.filter { userIds[it] == null }
        when {
            taxon == null -> problems[n.id] = Strings.Upload.unknownSpecies
            lists != null && unfit != null -> problems[n.id] = Strings.Upload.notForGroup(unfit, lists.name)
            missing.isNotEmpty() -> problems[n.id] = Strings.Upload.unknownCoObserver(missing.map { users[it]?.name ?: it })
            n.privateComment.length > MAX_COMMENT -> problems[n.id] = Strings.Upload.privateTooLong
            n.publicComment.length > MAX_COMMENT -> problems[n.id] = Strings.Upload.publicTooLong
            else -> bodies += n to sightingJson(n, taxon, listOf(me) + n.coObservers.mapNotNull { userIds[it] })
        }
    }
    if (problems.isNotEmpty()) return UploadResult.Blocked(problems)
    onSending()

    val failed = LinkedHashMap<Long, String>()
    var sent = 0
    for ((n, body) in bodies) {
        val r = platform.httpPostJson("${Country.sitesHost}/core/Sightings", h, body, timeoutMs = 15000)
        val answer = r.okBody()
        val id = answer?.let(::parseId)
        if (id != null) {
            onSent(n, id)
            sent++
        } else if (r is HttpResponse && r.status != 401) {
            failed[n.id] = parseErrorDetail(r.body)?.let(Strings.Upload::rejected) ?: Strings.Upload.failed(r)
        } else {
            // Logged out or no answer: the rest would fail the same way. Stop, and the next try
            // sends what's left.
            return UploadResult.Done(sent, failed, if (r is HttpResponse) Interruption.LoggedOut else Interruption.Failed(Strings.Upload.lost(r)))
        }
    }
    return UploadResult.Done(sent, failed)
}
