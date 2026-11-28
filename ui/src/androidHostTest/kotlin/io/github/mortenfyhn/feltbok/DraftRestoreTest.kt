package io.github.mortenfyhn.feltbok

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The editor's draft survives Android killing the app (#201): a new view model on the same files
 *  reopens the editor with it, and saves it the same way. */
@OptIn(ExperimentalCoroutinesApi::class)
class DraftRestoreTest {
    private val main = UnconfinedTestDispatcher()
    private val platform = FakePlatform()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    private val scope = CoroutineScope(main)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun note(id: Long) = Note(
        id = id, time = id, species = "gråspurv", latin = "Passer domesticus", count = 1, age = "", activity = "",
        sex = "", publicComment = "", privateComment = "", locName = "Sted", locFull = "", lat = 59.9, lon = 10.7,
    )

    /** Lets the draft's writer see the changes and finish its pause, as the running app would. */
    private fun settle() {
        Snapshot.sendApplyNotifications()
        main.scheduler.advanceUntilIdle()
    }

    /** A view model with its draft writer running, as the app's UI runs it. */
    private fun start() = loadedViewModel(platform).also { vm -> scope.launch { vm.keepDraftSaved() } }

    /** The app after Android killed it: a new view model on the same files. */
    private fun restart() = start()

    @Test
    fun aNewNoteSurvives() {
        val vm = start()
        vm.startAdd()
        vm.pickArbitrarySpecies("kjøttmeis")
        vm.setCount(3)
        vm.dPub = "ved foringsbrettet"
        settle()

        val after = restart()
        assertEquals(Screen.DETAIL, after.screen)
        after.save()
        val saved = after.notes.single()
        assertEquals(listOf("kjøttmeis", 3, "ved foringsbrettet", vm.dTime), listOf(saved.species, saved.count, saved.publicComment, saved.time))
    }

    @Test
    fun anEditSurvives() {
        saveNotes(platform.storage, listOf(note(1), note(2)))
        val vm = start()
        vm.editNote(vm.notes.first { it.id == 1L })
        vm.dPriv = "hørt, ikke sett"
        settle()

        val after = restart()
        assertTrue(after.isEditing)
        after.save()
        assertEquals(listOf(note(1).copy(privateComment = "hørt, ikke sett"), note(2)), after.notes.sortedBy { it.id })
    }

    @Test
    fun aBatchEditSurvives() {
        saveNotes(platform.storage, listOf(note(1), note(2).copy(age = "Adult")))
        val vm = start()
        vm.setSelection(listOf(1, 2))
        vm.startBatchEdit()
        vm.setCount(5)
        settle()

        val after = restart()
        assertTrue(after.batchEditing)
        after.save()
        // Only the count changed: the batch still writes only what you changed.
        assertEquals(listOf(note(1).copy(count = 5), note(2).copy(count = 5, age = "Adult")), after.notes.sortedBy { it.id })
    }

    @Test
    fun aClosedEditorLeavesNoDraft() {
        val vm = start()
        for (close in listOf(vm::save, vm::cancel, vm::discardDraft)) {
            vm.startAdd()
            vm.pickArbitrarySpecies("kjøttmeis")
            settle()
            close()
            settle()
            assertEquals(Screen.LIST, restart().screen)
        }
    }
}
