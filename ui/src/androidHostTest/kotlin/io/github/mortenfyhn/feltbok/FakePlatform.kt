package io.github.mortenfyhn.feltbok

import kotlinx.coroutines.flow.MutableStateFlow

/** A [Platform] whose web answers are set per URL fragment, recording requests and toasts. */
class FakePlatform : Platform {
    override val storage = object : Storage {
        val files = HashMap<String, String>()
        override fun exists(name: String) = name in files
        override fun read(name: String) = files[name]
        override fun write(name: String, text: String) {
            check(!failWrites) { "disk full" }
            files[name] = text
        }
        override fun append(name: String, text: String) { files[name] = files[name].orEmpty() + text }
        override fun delete(name: String) { files.remove(name) }
        override fun list() = files.keys.toList()
        override fun readAsset(name: String): String? = null
    }

    /** What the fake location source reports as [LocationSource.off]. */
    val locationOff = MutableStateFlow(false)

    /** What the fake location source reports as [LocationSource.fix]. */
    val gps = MutableStateFlow<GpsFix?>(null)
    override val location = object : LocationSource {
        override val fix = gps
        override val off = locationOff
        override fun start() = Unit
        override fun stop() = Unit
    }

    var cookie: String? = null
    var failWrites = false

    /** URL fragment -> answer (null: the request fails). The first matching fragment wins. */
    val answers = LinkedHashMap<String, (String) -> String?>()
    val requests: MutableList<Pair<String, Map<String, String>>> = java.util.Collections.synchronizedList(ArrayList<Pair<String, Map<String, String>>>())
    val toasts: MutableList<String> = java.util.Collections.synchronizedList(ArrayList<String>())

    fun requestsTo(fragment: String) = synchronized(requests) { requests.filter { fragment in it.first } }

    override fun toast(message: String, long: Boolean) { toasts += message }

    /** URL fragment -> HTTP error status, checked before [answers]. */
    val errors = LinkedHashMap<String, Int>()

    /** Failed requests (null answers) say the device is offline. */
    var offline = false

    override suspend fun httpGet(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResult {
        requests += url to headers
        errors.entries.firstOrNull { it.key in url }?.let { return HttpResponse(it.value, "") }
        return answers.entries.firstOrNull { it.key in url }?.value?.invoke(url)?.let { HttpResponse(200, it) }
            ?: NoAnswer(offline)
    }

    /** POST bodies by URL, and the answer to give each (default: no answer). */
    val posts: MutableList<Pair<String, String>> = java.util.Collections.synchronizedList(ArrayList())
    var postAnswer: (String) -> HttpResult = { NoAnswer(offline) }

    override suspend fun httpPostJson(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpResult {
        posts += url to body
        return postAnswer(body)
    }

    override suspend fun siteCookie() = cookie
    override fun clearCookies() { cookie = null }

    companion object {
        fun site(id: Int, name: String, private: Boolean, lat: Double = 59.905, lon: Double = 10.71) =
            """{"id":$id,"name":"$name","latitude":$lat,"longitude":$lon,"isPrivate":$private,"accuracy":10,""" +
                """"municipalityName":"Oslo","parentSiteId":null,"isPolygon":false,"polygonCoordinates":null}"""

        fun loggedInClaims(seconds: Long = 3600) = """[{"type":"bff:session_expires_in","value":$seconds}]"""
    }
}

/** A view model with its bundled-locality load finished. With an unconfined Main, that load lands on
 *  a background thread, so a test that doesn't wait races it (or resetMain in tearDown). */
fun loadedViewModel(platform: Platform = FakePlatform()): MainViewModel {
    val vm = MainViewModel(platform)
    val until = System.currentTimeMillis() + 5000
    while (!vm.localitiesLoaded) {
        check(System.currentTimeMillis() < until) { "timed out waiting for bundled localities" }
        Thread.sleep(10)
    }
    return vm
}
