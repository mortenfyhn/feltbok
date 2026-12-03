package io.github.mortenfyhn.feltbok

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.GeoPoint
import kotlin.math.abs

/** Saving a new spot closes its panel and leaves you on the picker map, to see it and tap it. The
 *  highlight and the tap are drawn on the osmdroid map, so they stay on the manual checklist. */
@RunWith(AndroidJUnit4::class)
class NewLocalityFlowTest {
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun savingANewSpotStaysOnThePicker() {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.openCurrentLocalityPicker() }

        rule.onNodeWithText(Strings.Picker.newButton).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Brygga")
        rule.onNodeWithText(Strings.Picker.save).performClick()

        rule.onNodeWithText(Strings.Picker.titlePick).assertIsDisplayed()
        rule.onNodeWithText(Strings.Picker.save).assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(Screen.LOCALITY, vm.screen)
            assertTrue(vm.localities.any { it.newLoc && it.lokalitet == "Brygga" })
        }
    }

    /** Opening the panel hides the footer and the header button, which changes the map's size. The
     *  map must still not move on screen. No GPS fix, so follow mode doesn't re-centre it. */
    @Test
    fun newSpotButtonDoesNotMoveTheMap() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val platform = object : Platform by AndroidPlatform(app) {
            override val location = object : LocationSource {
                override val fix = MutableStateFlow<GpsFix?>(null)
                override fun start() = Unit
                override fun stop() = Unit
            }
        }
        val vm = MainViewModel(platform)
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.openCurrentLocalityPicker() }
        var map: PickerMapView? = null
        rule.waitUntil(5_000) {
            rule.runOnUiThread { map = findPickerMap(rule.activity.window.decorView)?.takeIf { it.width > 0 } }
            map != null
        }
        val m = map!!

        // A point a third down the map, in window pixels, before and after opening the panel.
        val at = IntArray(2)
        var geo = GeoPoint(0.0, 0.0)
        var winX = 0; var winY = 0
        rule.runOnIdle {
            m.getLocationInWindow(at)
            winX = at[0] + m.width / 2; winY = at[1] + m.height / 3
            geo = GeoPoint(m.projection.fromPixels(winX - at[0], winY - at[1]))
        }
        rule.onNodeWithText(Strings.Picker.newButton).performClick()
        rule.runOnIdle {
            m.getLocationInWindow(at)
            val p = m.projection.toPixels(geo, null)
            val dx = p.x + at[0] - winX; val dy = p.y + at[1] - winY
            assertTrue("moved by ($dx, $dy) px", abs(dx) <= 1 && abs(dy) <= 1)
        }
    }
}
