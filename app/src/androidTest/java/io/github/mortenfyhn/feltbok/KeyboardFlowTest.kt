package io.github.mortenfyhn.feltbok

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bottom buttons stay out of the way while the keyboard is open, so they don't ride up above the keys.
 *
 * Needs a soft keyboard on the device. The activity is made edge-to-edge as `MainActivity` is:
 * otherwise the window absorbs the keyboard and Compose never sees its height.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardFlowTest {
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun start(): MainViewModel {
        rule.runOnUiThread { rule.activity.enableEdgeToEdge() }
        val vm = MainViewModel(rule.activity.application)
        rule.setContent { App(vm) }
        return vm
    }

    private fun waitUntilDisplayed(text: String, shown: Boolean) =
        rule.waitUntil(5_000) { rule.onNodeWithText(text).isDisplayed() == shown }

    @Test
    fun editorKeyboardCoversSlettAndLagre() {
        val vm = start()
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }
        rule.onNodeWithText("kjøttmeis", substring = true).performClick()

        // The count is the editor's only text field; the comments open in a dialog.
        rule.onNode(hasSetTextAction()).performClick()
        waitUntilDisplayed(Strings.Detail.delete, shown = false)
        rule.onNodeWithText(Strings.Detail.save).assertIsNotDisplayed()

        rule.onNode(hasSetTextAction()).performImeAction()
        waitUntilDisplayed(Strings.Detail.delete, shown = true)
    }

    /** Writing a comment leaves an editor scrolled to the bottom where it was. Slett and Lagre used to
     *  hide while the comment's keyboard was up, so the form grew as it slid away and lost its place. */
    @Test
    fun aCommentLeavesTheEditorWhereItWas() {
        rule.runOnUiThread {
            rule.activity.enableEdgeToEdge()
            // As MainActivity's manifest has it, so the editor's window sees the comment's keyboard too.
            @Suppress("DEPRECATION")
            rule.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val vm = MainViewModel(rule.activity.application)
        // Large text, so the editor scrolls on any screen.
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) { App(vm) }
        }
        rule.runOnUiThread { vm.seedNote("kjøttmeis"); vm.editNote(vm.notes.single()) }
        val editor = rule.onNode(SemanticsMatcher.keyIsDefined(VerticalScrollAxisRange))
        fun offset() = editor.fetchSemanticsNode().config[VerticalScrollAxisRange].value()
        repeat(3) { editor.performTouchInput { swipeUp() } }
        rule.waitForIdle()
        val bottom = offset()
        assertTrue("the editor must scroll for this test to mean anything", bottom > 0f)

        rule.onNodeWithText(Strings.Detail.commentPublic).performClick()
        android.os.SystemClock.sleep(1_000)   // for the keyboard to come up
        rule.onNodeWithText(Strings.Detail.commentDone).performClick()
        android.os.SystemClock.sleep(1_000)   // and go down again
        rule.waitForIdle()
        assertEquals(bottom, offset())
    }

    @Test
    fun pickerKeyboardCoversSlaAvAlle() {
        val vm = start()
        rule.runOnUiThread { vm.addAoUser(AoUser("Kari", "kari", "", null)) }
        rule.onNodeWithText(Strings.CoObs.none).performClick()
        rule.onNodeWithText(Strings.CoObs.allOff).assertIsDisplayed()

        rule.onNode(hasSetTextAction()).performClick()
        waitUntilDisplayed(Strings.CoObs.allOff, shown = false)
    }

    /** Folding the keyboard away leaves a co-observer list scrolled to the bottom where it was. */
    @Test
    fun theKeyboardLeavesTheCoObserverListWhereItWas() {
        val vm = start()
        rule.runOnUiThread { (1..30).forEach { vm.addAoUser(AoUser("Navn $it", "navn$it", "", null)) } }
        rule.onNodeWithText(Strings.CoObs.none).performClick()
        val list = rule.onNode(SemanticsMatcher.keyIsDefined(VerticalScrollAxisRange))
        fun offset() = list.fetchSemanticsNode().config[VerticalScrollAxisRange].value()
        repeat(3) { list.performTouchInput { swipeUp() } }
        rule.waitForIdle()
        val bottom = offset()
        assertTrue("the list must scroll for this test to mean anything", bottom > 0f)

        rule.onNode(hasSetTextAction()).performClick()
        android.os.SystemClock.sleep(1_000)   // for the keyboard to come up
        rule.onNode(hasSetTextAction()).performImeAction()
        android.os.SystemClock.sleep(1_000)   // and go down again
        rule.waitForIdle()
        assertEquals(bottom, offset())
    }
}
