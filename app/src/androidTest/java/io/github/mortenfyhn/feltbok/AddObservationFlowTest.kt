package io.github.mortenfyhn.feltbok

import android.app.Application
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * The core add-observation loop, driven through the real screens on the minified releaseTest
 * variant: search a species -> save -> it shows in the list. This is the kind of plumbing
 * regression unit tests can't catch (a broken nav step, a wrongly-disabled Save), and - running on
 * the shrunk variant - it doubles as R8 cover for the Compose UI path (#142).
 *
 * Saving needs a locality, which normally comes from GPS or the locality-picker map. Neither drives
 * reliably in a test (no fix; the map is pixel/projection-bound), so we seed one through the
 * picker's own public entry point [MainViewModel.createNewLocality] and [MainViewModel.pickLocality] - the only non-UI steps.
 */
@RunWith(AndroidJUnit4::class)
class AddObservationFlowTest {
    // Order matters only in that the wipe must precede the test body; both rules wrap it, so either
    // nesting works. Explicit orders keep that from being accidental.
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createComposeRule()

    // The search's keyboard is still closing over Lagre, and a tap on Lagre under it is lost. Its
    // visible part is as tall as the button once the keyboard is gone.
    private fun clickSave() {
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText(Strings.Detail.save).fetchSemanticsNodes().singleOrNull()
                ?.let { it.boundsInRoot.height.roundToInt() == it.size.height } == true
        }
        rule.onNodeWithText(Strings.Detail.save).performClick()
    }

    @Test
    fun addObservationAppearsInList() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(app)
        rule.setContent { App(vm) }

        // On the empty list the + button carries a label, so a first-time user sees where to start.
        // The label's text lives only in the unmerged tree; the button clears its children's semantics.
        rule.onNodeWithText(Strings.Notes.newNote, useUnmergedTree = true).assertIsDisplayed()

        // List -> the + button opens species search.
        rule.onNodeWithText("+").performClick()

        // Type a prefix (not the full name) so the field's own text stays distinct from the result
        // row's "kjøttmeis" - otherwise onNodeWithText would match both. Results are debounced.
        rule.onNode(hasSetTextAction()).performTextInput("kjøttmei")
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("kjøttmeis", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("kjøttmeis", substring = true).performClick()

        // Detail screen: Save is disabled without a locality. Seed one (see class note).
        rule.runOnUiThread { vm.pickLocality(vm.createNewLocality(63.43, 10.39, 100, "Testlokalitet")) }

        // Save returns to the list, where NoteRow renders "<count> <species>".
        clickSave()
        rule.onNodeWithText("kjøttmeis", substring = true).assertIsDisplayed()
        // With a note in the list, the button shrinks back to a plain + (after its collapse animation).
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText(Strings.Notes.newNote, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    // A species not in the list can be typed in (#144); the export looks it up by name. Changing it
    // starts the search from the typed name, cursor at the end, so a typo is fixed in place.
    @Test
    fun aTypedSpeciesCanBeSavedAndFixed() {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
        rule.setContent { App(vm) }
        rule.onNodeWithText("+").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("sitronsommerfug")
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText(Strings.Search.add("sitronsommerfug")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(Strings.Search.add("sitronsommerfug")).performClick()
        rule.runOnUiThread { vm.pickLocality(vm.createNewLocality(63.43, 10.39, 100, "Testlokalitet")) }
        clickSave()

        rule.onNodeWithText("sitronsommerfug", substring = true).performClick()
        rule.onNodeWithText("sitronsommerfug").performClick() // the species row opens the search
        rule.onNode(hasSetTextAction()).performTextInput("l")
        rule.onNode(hasSetTextAction()).assert(hasText("sitronsommerfugl"))
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText(Strings.Search.add("sitronsommerfugl")).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
