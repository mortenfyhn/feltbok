package io.github.mortenfyhn.feltbok

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A name typed in before co-observers had to be users is linked to a user once, and that fixes it
 *  everywhere: your list, the party and every note. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkCoObsTest {
    private val p = FakePlatform()
    private lateinit var vm: MainViewModel
    private val ola = AoUser("Ola Nordmann", "olan", "Oslo")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        saveCoObsUses(p.storage, mapOf("Ola Nordmann" to 3))
        saveParty(p.storage, listOf("Ola Nordmann"))
        vm = loadedViewModel(p)
        vm.notes += Note(
            id = 1, species = "Gråspurv", latin = "Passer domesticus", count = 1, age = "", activity = "", sex = "",
            publicComment = "", privateComment = "", locName = "Sted", locFull = "", lat = 59.9, lon = 10.7,
            coObservers = listOf("Ola Nordmann"),
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun linkingReplacesTheNameInTheListThePartyAndEveryNote() {
        assertTrue(vm.isUnlinked("Ola Nordmann"))
        vm.linkCoObs("Ola Nordmann", ola)

        assertFalse(vm.isUnlinked("olan"))
        assertEquals(listOf("olan"), vm.coObserverOptions())
        assertEquals(listOf("olan"), vm.party)
        assertEquals(listOf("olan"), vm.notes.single().coObservers)
        val again = loadedViewModel(p) // persisted
        assertEquals(listOf("olan"), again.notes.single().coObservers)
        assertEquals(listOf("olan"), again.party)
    }

    // Regression: linking from the editor also changed the open note, so Lagre stayed off.
    @Test
    fun theNoteOpenInTheEditorGetsTheLinkOnLagre() {
        vm.editNote(vm.notes.single())
        vm.linkCoObs("Ola Nordmann", ola)
        assertEquals(listOf("Ola Nordmann"), vm.notes.single().coObservers)
        assertTrue(vm.draftHasChanges())
        vm.save()
        assertEquals(listOf("olan"), vm.notes.single().coObservers)
    }

    // Regression: a typed brukeralias links to itself, so the notes don't change, and Lagre stayed off.
    @Test
    fun linkingATypedAliasInTheEditorTurnsLagreOn() {
        vm.notes[0] = vm.notes[0].copy(coObservers = listOf("olan"))
        vm.setSelection(listOf(1L))
        vm.startBatchEdit() // how the export screen opens the notes to fix
        assertFalse(vm.draftHasChanges())
        vm.linkCoObs("olan", ola)
        assertTrue(vm.draftHasChanges())
        vm.save()
        assertFalse(vm.isUnlinked(vm.notes.single().coObservers.single()))
    }

    // Linking one of two typed names leaves the note on the export screen's list, for the other.
    @Test
    fun aNoteWithAnotherUnlinkedNameStaysToFix() {
        vm.notes[0] = vm.notes[0].copy(coObservers = listOf("Ola Nordmann", "Per Hansen"), locId = "352401")
        p.cookie = "c"
        p.answers["/bff/user"] = { """[{"type":"user_id","value":"58758"}]""" }
        vm.openExport()
        vm.uploadExported()
        val until = System.currentTimeMillis() + 5000
        while (vm.upload !is UploadState.Finished) { check(System.currentTimeMillis() < until); Thread.sleep(10) }
        vm.linkCoObs("Ola Nordmann", ola)
        assertEquals(mapOf(1L to Strings.Upload.unlinked(listOf("Per Hansen"))), vm.exportProblems())
    }
}
