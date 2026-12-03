package io.github.mortenfyhn.feltbok

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.GeoPoint
import kotlin.math.cos

/**
 * Taps on the picker map pick the locality under the finger: a real tap on the osmdroid map,
 * through its projection, to the picked locality. `MapPickerTest` covers the rules on the JVM;
 * this covers the pre-release checklist's map taps. The app's bundled localities are swapped for
 * the few below, so each tap has a known answer, and the network is off.
 */
@RunWith(AndroidJUnit4::class)
class MapTapTest {
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val instr = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: MainViewModel
    private lateinit var map: PickerMapView

    @Test
    fun picksTheTappedLocalityZoomedOutAndIn() {
        open()
        camera(VATNET, zoom = 13.0)
        tapAndExpect(at(VATNET), VATNET)
        camera(STEINEN, zoom = 17.0)
        tapAndExpect(at(STEINEN), STEINEN)
    }

    /** Points closer together than a finger's reach: the one nearest the tap wins. */
    @Test
    fun inADenseClusterTheTappedOneIsPicked() {
        open()
        camera(B, zoom = 17.0)
        for (loc in listOf(A, B, C)) tapAndExpect(at(loc), loc)
    }

    @Test
    fun aPolygonIsPickedFromInsideButNotFromWellOutside() {
        open()
        camera(TORGET, zoom = 16.0)
        tapAndExpect(at(63.4330, 10.4020), null)          // 110 m north of its edge
        tapAndExpect(at(63.4302, 10.4004), TORGET)        // inside, near a corner, far from the centre
    }

    /** Zoomed in, a locality far bigger than the screen can't be tapped, but one inside it can.
     *  Zoomed out until it fits, it can. */
    @Test
    fun aLocalityFillingTheScreenIsPickedOnlyOnceZoomedOut() {
        open()
        camera(GeoPoint(63.3475, 10.30), zoom = 17.0)
        tapAndExpect(at(63.345, 10.30), null)
        tapAndExpect(at(HOLMEN), HOLMEN)
        camera(FJORDEN, zoom = 11.0)
        tapAndExpect(at(63.32, 10.25), FJORDEN)
    }

    /** A tap a little outside a circle's edge still picks it; one well outside doesn't. */
    @Test
    fun aNearMissOutsideACircleStillPicksIt() {
        open()
        camera(RINGEN, zoom = 17.0)
        val edge = at(RINGEN.lat, RINGEN.lon + RINGEN.radius / (111_320.0 * cos(Math.toRadians(RINGEN.lat))))
        val dp = map.resources.displayMetrics.density
        tapAndExpect(edge.copy(x = edge.x + 40 * dp), null)
        tapAndExpect(edge.copy(x = edge.x + 10 * dp), RINGEN)
    }

    @Test
    fun aNewSpotCanBeTappedAfterLagre() {
        open()
        camera(GeoPoint(63.47, 10.40), zoom = 17.0)
        rule.onNodeWithText(Strings.Picker.newButton).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Brygga")
        rule.onNodeWithText(Strings.Picker.save).performClick()
        rule.waitForIdle()
        val created = vm.localities.single { it.newLoc }
        // The name's keyboard folds away after Lagre and resizes the map, moving the spot on screen.
        // The keyboard counts as hidden as soon as it starts to close, so wait for the spot to settle.
        rule.waitUntil(5_000) { ViewCompat.getRootWindowInsets(map)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        var last = at(created)
        rule.waitUntil(5_000) {
            SystemClock.sleep(100)
            val now = at(created)
            (now == last).also { last = now }
        }
        tapAndExpect(last, created)
    }

    /** A copy opens the picker on the copied note's locality, not where the GPS is. */
    @Test
    fun aCopyOpensThePickerOnItsLocality() {
        open(fix = GpsFix(RINGEN.lat, RINGEN.lon, 5f, SystemClock.elapsedRealtimeNanos())) {
            it.dLoc = STEINEN
            it.copyAsNew()
        }
        val c = map.mapCenter
        assertEquals(STEINEN.lat, c.latitude, 1e-5)
        assertEquals(STEINEN.lon, c.longitude, 1e-5)
    }

    private data class Px(val x: Float, val y: Float)

    private fun open(fix: GpsFix? = null, before: (MainViewModel) -> Unit = {}) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val real = AndroidPlatform(app)
        val csv = "id,lokalitet,hovedlokalitet,kommune,fylke,lat,lon,count,observers,radius,geometry,public,mine,super\n" +
            ALL.joinToString("") { liveLocalityRow(it) }
        val platform = object : Platform by real {
            override val storage = object : Storage by real.storage {
                override fun readAsset(name: String) = if (name == "localities.csv") csv else real.storage.readAsset(name)
            }
            override val location = object : LocationSource {
                override val fix = MutableStateFlow(fix)
                override val off = MutableStateFlow(false)
                override fun start() = Unit
                override fun stop() = Unit
            }
            override suspend fun httpGet(url: String, headers: Map<String, String>, timeoutMs: Int) = NoAnswer(offline = true)
            override suspend fun httpPostJson(url: String, headers: Map<String, String>, body: String, timeoutMs: Int) =
                NoAnswer(offline = true)
        }
        vm = MainViewModel(platform)
        rule.waitUntil(5_000) { vm.fix == fix }
        rule.runOnUiThread { before(vm); vm.openLocalityPicker() }
        rule.setContent { LocalityScreen(vm) }
        rule.waitUntil(5_000) { vm.localitiesLoaded }
        rule.waitUntil(5_000) {
            var found: PickerMapView? = null
            rule.runOnUiThread { found = findPickerMap(rule.activity.window.decorView)?.takeIf { it.width > 0 } }
            found?.let { map = it }
            found != null
        }
    }

    private fun camera(at: GeoPoint, zoom: Double) {
        instr.runOnMainSync { map.controller.setZoom(zoom); map.controller.setCenter(at) }
        rule.waitForIdle()
    }

    private fun camera(loc: Locality, zoom: Double) = camera(GeoPoint(loc.lat, loc.lon), zoom)

    /** Where [lat], [lon] is on the map view, in its own pixels. */
    private fun at(lat: Double, lon: Double): Px {
        var px = Px(0f, 0f)
        instr.runOnMainSync { map.projection.toPixels(GeoPoint(lat, lon), null).let { px = Px(it.x.toFloat(), it.y.toFloat()) } }
        return px
    }

    private fun at(loc: Locality) = at(loc.lat, loc.lon)

    /** Taps the map at [px] and checks which locality it picked: [expected], or none. */
    private fun tapAndExpect(px: Px, expected: Locality?) {
        rule.runOnUiThread { vm.dLoc = null }
        // Two quick taps would make a double tap, which picks nothing.
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout() + 100L)
        instr.runOnMainSync {
            val t0 = SystemClock.uptimeMillis()
            for ((action, t) in listOf(MotionEvent.ACTION_DOWN to t0, MotionEvent.ACTION_UP to t0 + 50)) {
                val e = MotionEvent.obtain(t0, t, action, px.x, px.y, 0)
                map.dispatchTouchEvent(e)
                e.recycle()
            }
        }
        // Past the picked locality's highlight, after which the pick is made. On the test's clock,
        // which a sleep doesn't move.
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(expected?.lokalitet, vm.dLoc?.lokalitet)
    }

    private fun findPickerMap(v: View): PickerMapView? = when (v) {
        is PickerMapView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findPickerMap(v.getChildAt(it)) }
        else -> null
    }

    private companion object {
        fun loc(name: String, lat: Double, lon: Double, radius: Double = 0.0, polygon: List<DoubleArray> = emptyList()) =
            Locality(id = name, lokalitet = name, hovedlokalitet = "", kommune = "Testkommune",
                lat = lat, lon = lon, observers = 0, radius = radius, polygon = polygon)

        fun square(s: Double, w: Double, n: Double, e: Double) =
            listOf(doubleArrayOf(s, w), doubleArrayOf(n, w), doubleArrayOf(n, e), doubleArrayOf(s, e), doubleArrayOf(s, w))

        val VATNET = loc("Vatnet", 63.40, 10.40, radius = 400.0)
        val STEINEN = loc("Steinen", 63.41, 10.40, radius = 10.0)

        // About 25 m apart: within a finger's reach of each other at zoom 17.
        val A = loc("Odden A", 63.42, 10.4000)
        val B = loc("Odden B", 63.42, 10.4005)
        val C = loc("Odden C", 63.42, 10.4010)
        val TORGET = loc("Torget", 63.431, 10.402, polygon = square(63.430, 10.400, 63.432, 10.404))

        // About 10 by 10 km, with a point inside it.
        val FJORDEN = loc("Fjorden", 63.345, 10.30, polygon = square(63.30, 10.20, 63.39, 10.40))
        val HOLMEN = loc("Holmen", 63.35, 10.30)
        val RINGEN = loc("Ringen", 63.45, 10.40, radius = 50.0)
        val ALL = listOf(VATNET, STEINEN, A, B, C, TORGET, FJORDEN, HOLMEN, RINGEN)
    }
}
