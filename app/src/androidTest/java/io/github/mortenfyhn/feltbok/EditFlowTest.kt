package io.github.mortenfyhn.feltbok

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Editor wiring that sits on top of already-tested logic: that "Kopier" carries the copied note's
 * locality into the fresh draft (#136-era), and that batch edit (#120) writes only to the marked
 * notes. `SelectionLogicTest` and `applyBatchEdit` cover the set-maths and the transform on the JVM;
 * what they can't see is whether the editor is actually handed the right notes and the result lands
 * back in the list.
 *
 * The fields themselves are set through the ViewModel rather than by driving the number pad: the
 * wiring under test is "Endre opens the batch editor for the marks, and Lagre applies to all of
 * them", not the count field's own input handling.
 */
@RunWith(AndroidJUnit4::class)
class EditFlowTest {
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createComposeRule()

    private fun start(): MainViewModel {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
        rule.setContent { App(vm) }
        return vm
    }

    /**
     * Copying must keep the locality the original already had. The centring that depends on it
     * (`pickerCamera`) is unit-tested but not assertable here — the map is an
     * AndroidView, so its centre never reaches the semantics tree.
     */
    @Test
    fun copyCarriesTheLocalityIntoTheNewDraft() {
        val vm = start()
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }

        rule.onNodeWithText("kjøttmeis", substring = true).performClick()
        rule.onNodeWithText(SEED_LOCALITY, substring = true).assertIsDisplayed()

        // Copy commits the open draft and slides in a near-identical one, still on this screen.
        rule.onNodeWithText(Strings.Detail.copy).performClick()
        rule.onNodeWithText(SEED_LOCALITY, substring = true).assertIsDisplayed()
    }

    @Test
    fun aCommentStopsAtTheSitesLimit() {
        val vm = start()
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }
        rule.onNodeWithText("kjøttmeis", substring = true).performClick()
        rule.onNodeWithText(Strings.Detail.commentPublic).performClick()
        // The page's text field; the editor's count field is behind the dialog.
        rule.onNode(hasSetTextAction() and hasText("")).performTextInput("x".repeat(300))
        assertEquals(MAX_COMMENT, vm.dPub.length)
        rule.onNodeWithText(Strings.Detail.commentLength(MAX_COMMENT, MAX_COMMENT)).assertIsDisplayed()
    }

    /** An odd count "I par" would be refused on export, so the editor says why and won't save it. */
    @Test
    fun anOddCountInPairsBlocksSaving() {
        val vm = start()
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }
        rule.onNodeWithText("kjøttmeis", substring = true).performClick()
        rule.runOnUiThread { vm.dSex = "I par" }
        rule.onNodeWithText(Strings.Upload.oddPair).assertIsDisplayed()
        rule.onNodeWithText(Strings.Detail.save).assertIsNotEnabled()
    }

    /** An end before the start is kept and marked, and the time editor won't close on it. */
    @Test
    fun anEndBeforeTheStartBlocksTheTimeEditor() {
        val vm = start()
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }
        rule.onNodeWithText("kjøttmeis", substring = true).performClick()
        rule.onNodeWithText(Strings.Detail.time).performClick()
        rule.runOnUiThread { vm.dEndTime = vm.dTime - 3_600_000 } // as if picked in the end's time dialog
        rule.onNodeWithText(Strings.Time.endBeforeStart).assertIsDisplayed()
        rule.onNodeWithText(Strings.Time.done).assertIsNotEnabled()
    }

    @Test
    fun batchEditWritesOnlyToTheMarkedNotes() {
        val vm = start()
        val names = vm.species.map { it.norsk }.filter { it.isNotBlank() }.distinct().take(3)
        rule.runOnUiThread { names.forEach { vm.seedNote(it) } }

        // Newest first, so the two most recently seeded head the list; mark those and leave the third.
        val marked = listOf(names[2], names[1])
        val untouched = names[0]
        rule.runOnUiThread { vm.setSelection(vm.notes.take(2).map { it.id }) }

        rule.onNodeWithText(Strings.Notes.edit).performClick()
        rule.onNodeWithText(Strings.Notes.editTitle(2)).assertIsDisplayed()

        rule.runOnUiThread { vm.setCount(5) }
        rule.onNodeWithText(Strings.Detail.save).performClick()

        marked.forEach { rule.onNodeWithText("5 $it", substring = true).assertIsDisplayed() }
        rule.onNodeWithText("5 $untouched", substring = true).assertDoesNotExist()
    }

    /**
     * Emptying the count field means "unknown". It used to keep the old count, which then saved as
     * 1. Non-digits are dropped. The count is the editor's only text field.
     */
    @Test
    fun countFieldEmptiesToUnknownAndDropsNonDigits() {
        val vm = start()
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }
        rule.onNodeWithText("kjøttmeis", substring = true).performClick()

        rule.onNode(hasSetTextAction()).performTextReplacement("1a2")
        assertEquals(12, rule.runOnIdle { vm.dCount })
        rule.onNode(hasSetTextAction()).performTextReplacement("")
        assertEquals(UNKNOWN_COUNT, rule.runOnIdle { vm.dCount })
    }

    /** The same change to a second note explains batch edit, once: dismissed, it stays gone. */
    @Test
    fun repeatingAnEditShowsTheBatchTipOnce() {
        val vm = start()
        val names = vm.species.map { it.norsk }.filter { it.isNotBlank() }.distinct().take(3)
        rule.runOnUiThread { names.forEach { vm.seedNote(it) } }

        fun editCount(name: String) {
            rule.onNodeWithText(name, substring = true).performClick()
            rule.runOnUiThread { vm.setCount(5) }
            rule.onNodeWithText(Strings.Detail.save).performClick()
        }
        editCount(names[0])
        rule.onNodeWithText(Strings.Notes.batchTipTitle).assertDoesNotExist()
        editCount(names[1])
        rule.onNodeWithText(Strings.Notes.batchTipClose).performClick()

        editCount(names[2])
        rule.onNodeWithText(Strings.Notes.batchTipTitle).assertDoesNotExist()
    }
}
