package io.github.mortenfyhn.feltbok

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The export screen on the minified releaseTest variant.
 */
@RunWith(AndroidJUnit4::class)
class ExportFlowTest {
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createComposeRule()

    /**
     * Archiving from the export screen must report (and offer to undo) the notes it took. The
     * whole-list export scope aliases the live note list, so a bug there empties the undo payload
     * and the snackbar claims "0". One note, so no confirm dialog stands in the way.
     */
    @Test
    fun clearingTheExportReportsWhatItArchived() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app)))
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }

        // Deleting is offered once everything is exported.
        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Upload.button(1, all = true)).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.clearExported(1)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(Strings.Upload.clearExported(1)).performScrollTo().performClick()

        rule.onNodeWithText(Strings.Notes.deleted(1)).assertIsDisplayed()
        rule.onNodeWithText(Strings.Notes.undo).performClick()
        rule.onNodeWithText("kjøttmeis", substring = true).assertIsDisplayed()
    }

    /**
     * A whole export against a fake Artsobservasjoner, through the screen: the notes are sent, each
     * keeps its sighting id, and the screen ends on the result. The progress bar once crashed the app
     * right after the last note was sent, which only the screen could show.
     */
    /** You may want to review what's on the site without sending anything first. */
    @Test
    fun theReviewPageIsOneTapAwayBeforeExporting() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app)))
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }
        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Upload.openReview).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun exportingSendsTheNotesAndShowsTheResult() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app)))
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.seedNote("kjøttmeis"); vm.seedNote("blåmeis") }

        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Upload.button(2, all = true)).performClick()
        // Halfway, the greyed button still says what was tapped.
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.exportedOf(1, 2)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(Strings.Upload.button(2, all = true)).assertIsNotEnabled()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.allExported(2)).fetchSemanticsNodes().isNotEmpty() }

        rule.onNodeWithText(Strings.Upload.clearExported(2)).assertIsDisplayed() // offered once all are sent
        assertEquals(setOf(1L, 2L), vm.notes.mapNotNull { it.sightingId }.toSet())
    }

    /** A note with errors blocks the export; "Eksporter resten" sends the others, and the screen
     *  then offers to delete just those, with the note with errors hidden. The bar counts only
     *  the notes it sends. */
    @Test
    fun exportingTheRestLeavesTheNoteToFix() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app)))
        rule.setContent { App(vm) }
        rule.runOnUiThread {
            vm.seedNote("kjøttmeis"); vm.seedNote("blåmeis")
            vm.notes[0] = vm.notes[0].copy(sex = "I par", count = 1)
        }

        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Upload.button(2, all = true)).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.rest(1)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(Strings.Upload.rest(1)).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.clearExported(1)).fetchSemanticsNodes().isNotEmpty() }

        rule.onNodeWithText(Strings.Upload.allExported(1)).assertIsDisplayed()
        // Greyed with the label it was tapped with.
        rule.onNodeWithText(Strings.Upload.rest(1)).assertIsNotEnabled()
        // Left out on purpose, so hidden, as with a selection.
        rule.onNodeWithText(Strings.Upload.blocked(1)).assertDoesNotExist()
        rule.onNodeWithText(vm.exportProblems().values.single(), substring = true).assertDoesNotExist()
    }

    /** An export that stops offers the same "Eksporter resten", with what's left. */
    @Test
    fun anExportThatStopsOffersTheRest() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app), offlineAfter = 1))
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.seedNote("kjøttmeis"); vm.seedNote("blåmeis"); vm.seedNote("grønnfink") }

        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Upload.button(3, all = true)).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.rest(2)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(Strings.Upload.exportedOf(1, 3)).assertIsDisplayed()
    }

    /** The notes to fix are marked as in the list: a long-press starts marking, and Slett deletes
     *  the marked ones, with an undo, and stays on the export screen. */
    @Test
    fun deletingAMarkedNoteToFixStaysOnTheExportScreen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app)))
        rule.setContent { App(vm) }
        rule.runOnUiThread {
            vm.seedNote("kjøttmeis"); vm.seedNote("blåmeis"); vm.seedNote("grønnfink")
            vm.notes[0] = vm.notes[0].copy(sex = "I par", count = 1)
            vm.notes[1] = vm.notes[1].copy(sex = "I par", count = 1)
        }

        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Upload.button(3, all = true)).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Upload.blocked(2)).fetchSemanticsNodes().isNotEmpty() }
        // Nothing was sent, so no progress bar that looks stuck.
        rule.onNodeWithText(Strings.Upload.exportedOf(0, 1)).assertDoesNotExist()
        // The list under the export screen shows the same notes and marks; the export screen's come last.
        rule.onAllNodesWithText(vm.notes[0].species, substring = true).onLast().performTouchInput { longClick() }
        rule.onAllNodesWithText(Strings.Notes.selected(1)).onLast().assertIsDisplayed()
        rule.onAllNodesWithText(Strings.Notes.deleteSelected).onLast().performClick()

        rule.onNodeWithText(Strings.Notes.deleted(1)).assertIsDisplayed()
        rule.onNodeWithText(Strings.Upload.blocked(1)).assertIsDisplayed()
        rule.onNodeWithText(Strings.Upload.rest(1)).assertIsDisplayed()
    }

    /** Without a login in the app, the export screen offers the text export: it copies the notes as
     *  text, and Tilbake returns to the export screen. */
    @Test
    fun withoutALoginTheTextExportCopiesTheNotes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(object : Platform by AndroidPlatform(app) { override suspend fun siteCookie(): String? = null })
        rule.setContent { App(vm) }
        rule.runOnUiThread { vm.seedNote("kjøttmeis") }

        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodesWithText(Strings.Export.text).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(Strings.Export.text).performClick()
        // The text field, not the list row under the overlay: only it has the header row.
        rule.onNode(hasText("Artsnavn", substring = true) and hasText("kjøttmeis", substring = true)).assertIsDisplayed()
        rule.onNodeWithText(Strings.Export.copy).performClick()
        rule.onNodeWithText(Strings.Export.copied).assertIsDisplayed()

        rule.onNodeWithText("‹ ${Strings.back}").performClick()
        rule.onNodeWithText(Strings.Upload.logIn).assertIsDisplayed()
    }

    /** Every note in the text export reaches «Kontroller funn», also one with errors, so Slett takes
     *  them all, with an undo. */
    @Test
    fun clearingTheTextExportDeletesEveryNote() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(FakeArtsobs(AndroidPlatform(app)))
        rule.setContent { App(vm) }
        rule.runOnUiThread {
            vm.seedNote("kjøttmeis"); vm.seedNote("blåmeis")
            vm.notes[0] = vm.notes[0].copy(sex = "I par", count = 1)
        }

        rule.onNodeWithText(Strings.Notes.export).performClick()
        rule.onNodeWithText(Strings.Export.text).performClick()
        rule.onNodeWithText(Strings.Export.clearAll(2)).performScrollTo().performClick()
        rule.onNodeWithText(Strings.Export.clearConfirm).performClick()

        rule.onNodeWithText(Strings.Notes.deleted(2)).assertIsDisplayed()
        assertEquals(0, vm.notes.size)
    }

    /** Logged in as user 1, and stores each sighting as sent, under ids 1, 2, ... Takes a moment per
     *  sighting like the real site, so the screen draws the progress bar. Goes offline after
     *  [offlineAfter] sightings. */
    private class FakeArtsobs(real: Platform, private val offlineAfter: Int = Int.MAX_VALUE) : Platform by real {
        private var lastId = 0L

        override suspend fun siteCookie() = "session"

        override suspend fun httpGet(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResult =
            if (url == Country.sessionUrl) HttpResponse(200, """[{"type":"user_id","value":"1"}]""") else HttpResponse(404, "")

        override suspend fun httpPostJson(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpResult {
            delay(300)
            if (lastId >= offlineAfter) return NoAnswer(offline = true)
            val sent = JSONObject(body)
            val site = sent.optJSONObject("newSiteInfo")?.let {
                JSONObject().put("name", it.getString("siteName")).put("accuracy", it.getInt("accuracy"))
                    .put("latitude", it.getDouble("latitude")).put("longitude", it.getDouble("longitude"))
            } ?: JSONObject().put("id", sent.getLong("siteId"))
            val observers = JSONArray()
            sent.getJSONArray("observerIds").let { ids -> for (i in 0 until ids.length()) observers.put(JSONObject().put("id", ids.getLong(i))) }
            val stored = sent.put("id", ++lastId).put("site", site).put("taxon", JSONObject().put("id", sent.getLong("taxonId")))
                .put("observers", observers)
            return HttpResponse(201, stored.toString())
        }
    }
}
