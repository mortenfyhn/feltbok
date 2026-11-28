package io.github.mortenfyhn.feltbok

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A note remembers that it was sent, so an export, on this visit or a later one, sends only the
 *  rest. Exporting again and deleting go by the same mark. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportVisitTest {
    private val p = FakePlatform()
    private lateinit var vm: MainViewModel
    private var lastId = 0L
    private var offlineAfter = Int.MAX_VALUE // how many POSTs get through before the connection goes

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        p.cookie = "c"
        p.answers["/bff/user"] = { """[{"type":"user_id","value":"58758"}]""" }
        p.answers["TaxonName/Search"] = { """[{"taxonId":3681,"speciesGroupId":8,"scientificName":{"name":"Larus canus"}}]""" }
        p.postAnswer = { body ->
            if (p.posts.size > offlineAfter) NoAnswer(offline = true)
            else HttpResponse(201, body.dropLast(1) + ""","id":${++lastId},"site":{"id":352401},"taxon":{"id":3681},"observers":[{"id":58758}]}""")
        }
        vm = loadedViewModel(p)
        val t = nowMs() - 3_600_000
        for (id in 1L..3L) {
            vm.notes += Note(
                id = id, time = t + id, species = "fiskemåke", latin = "Larus canus", count = 1, age = "", activity = "",
                sex = "", publicComment = "", privateComment = "", locName = "Uttian", locFull = "", lat = 63.77,
                lon = 8.87, locId = "352401",
            )
        }
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun export() {
        vm.uploadExported()
        val until = System.currentTimeMillis() + 5000
        while (vm.upload !is UploadState.Finished) {
            check(System.currentTimeMillis() < until) { "timed out waiting for the export" }
            Thread.sleep(10)
        }
    }

    private fun sent() = vm.sentThisVisit.sorted()

    @Test
    fun aRetrySendsOnlyTheUnsent() {
        offlineAfter = 1
        vm.openExport()
        export()
        assertEquals(Interruption.Failed("Mista internettilkoblinga"), ((vm.upload as UploadState.Finished).result as UploadResult.Done).stopped)
        assertEquals(listOf(1L), sent())

        offlineAfter = Int.MAX_VALUE
        p.posts.clear()
        export()
        assertEquals(2, p.posts.size)
        assertEquals(listOf(1L, 2L, 3L), sent())
    }

    // Export some, then all: a later visit sends what it's asked to, also the notes sent before.
    @Test
    fun aLaterVisitSendsEveryNote() {
        vm.setSelection(listOf(1L, 2L))
        vm.exportSelected()
        export()
        vm.closeExport()
        assertEquals(listOf(1L, 2L), vm.selected.sorted()) // still marked, for Slett in the list

        vm.clearSelection()
        vm.openExport()
        p.posts.clear()
        export()
        assertEquals(3, p.posts.size)
    }

    @Test
    fun clearingDeletesOnlyTheSentNotes() {
        offlineAfter = 1
        vm.openExport()
        export()
        vm.clearExported()
        assertEquals(listOf(2L, 3L), vm.notes.map { it.id }.sorted())
    }

    // The screen hides the notes "Eksporter resten" left out, but not one the site rejects.
    @Test
    fun exportingTheRestSkipsTheNotesToFixButNotOneTheSiteRejects() {
        vm.notes[1] = vm.notes[1].copy(sex = "I par") // an odd count "I par"
        vm.openExport()
        export()
        assertEquals(setOf(2L), vm.exportProblems().keys)
        assertTrue(p.posts.isEmpty())

        val accept = p.postAnswer
        p.postAnswer = { body -> if (p.posts.size == 2) HttpResponse(400, """{"detail":"Invalid arguments: Nope"}""") else accept(body) }
        export()
        assertEquals(2, p.posts.size)
        assertEquals(listOf(1L), sent())
        assertEquals(setOf(2L, 3L), vm.exportProblems().keys)
        assertEquals(listOf(2L), vm.skippedThisVisit.toList())
    }

    @Test
    fun theExportScreenMarksItsOwnNotesAndTheListGetsItsMarksBack() {
        vm.toggleSelect(3L)
        vm.openExport()
        assertTrue(vm.selected.isEmpty())
        vm.toggleSelect(1L)
        vm.closeExport()
        assertEquals(listOf(3L), vm.selected.toList())
    }

    @Test
    fun fixingTheMarkedNotesAtOnceReturnsToTheExportScreen() {
        vm.notes[0] = vm.notes[0].copy(sex = "I par")
        vm.notes[1] = vm.notes[1].copy(sex = "I par")
        vm.openExport()
        export()
        vm.setSelection(listOf(1L, 2L))
        vm.fixMarkedForUpload()
        vm.dCount = 2
        vm.save()
        assertTrue(vm.showExport)
        assertTrue(vm.exportProblems().isEmpty())
    }

    // Regression: the unlinked check ran only in the upload, so leaving the editor dropped it.
    @Test
    fun leavingTheEditorKeepsANoteWithAnUnlinkedNameToFix() {
        vm.notes[0] = vm.notes[0].copy(coObservers = listOf("Gro Tång"))
        vm.openExport()
        export()
        vm.setSelection(listOf(1L))
        vm.fixMarkedForUpload()
        vm.cancelBatchEdit()
        assertTrue(vm.showExport)
        assertEquals(setOf(1L), vm.exportProblems().keys)
    }

    // The bar counts only once sending starts: at 0 while the site checks the notes, it looked stuck.
    @Test
    fun theUploadIsSendingOnlyPastTheChecks() {
        val seen = mutableListOf<UploadState>()
        val session = p.answers.getValue("/bff/user")
        p.answers["/bff/user"] = { (vm.upload as? UploadState.Running)?.let { r -> seen += r }; session(it) }
        val post = p.postAnswer
        p.postAnswer = { seen += vm.upload; post(it) }
        vm.openExport()
        export()
        assertEquals(listOf(false, true, true, true), seen.map { (it as UploadState.Running).sending })
    }

    // Regression: leaving the editor re-ran only the app's own checks, so a problem only the site
    // finds (here a typed species it doesn't know) dropped off the list until the next export.
    @Test
    fun leavingTheEditorUnchangedKeepsAProblemOnlyTheSiteFinds() {
        vm.notes[0] = vm.notes[0].copy(species = "fantasifugl", latin = "")
        vm.openExport()
        export()
        assertEquals(setOf(1L), vm.exportProblems().keys)
        vm.fixForUpload(vm.notes[0])
        vm.cancel()
        assertTrue(vm.showExport)
        assertEquals(setOf(1L), vm.exportProblems().keys)
    }

    @Test
    fun deletingMarkedNotesTakesThemOffTheListToFix() {
        vm.notes[0] = vm.notes[0].copy(sex = "I par")
        vm.notes[1] = vm.notes[1].copy(sex = "I par")
        vm.openExport()
        export()
        vm.setSelection(listOf(1L))
        vm.deleteSelected()
        assertEquals(setOf(2L), vm.exportProblems().keys)
        vm.undo()
        assertEquals(setOf(1L, 2L), vm.exportProblems().keys)
    }
}
