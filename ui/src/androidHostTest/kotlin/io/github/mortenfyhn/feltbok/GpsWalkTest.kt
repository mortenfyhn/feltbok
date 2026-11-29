package io.github.mortenfyhn.feltbok

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** How the app follows you as you walk (#201), so a release needs no walk to check it. Two spots
 *  200 m apart, A south of B, out at sea where no bundled locality is near. */
@OptIn(ExperimentalCoroutinesApi::class)
class GpsWalkTest {
    private val platform = FakePlatform()
    private lateinit var vm: MainViewModel
    private lateinit var a: Locality
    private lateinit var b: Locality
    private var nanos = 0L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = loadedViewModel(platform)
        a = vm.createNewLocality(LAT, LON, 30, "A")
        b = vm.createNewLocality(LAT + 200 / M_PER_DEG, LON, 30, "B")
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Stand [northM] metres north of A, with the GPS [accuracyM] sure of it. */
    private fun standAt(northM: Int, accuracyM: Float = 5f) {
        nanos += 1_000_000_000
        platform.gps.value = GpsFix(LAT + northM / M_PER_DEG, LON, accuracyM, nanos)
    }

    private fun addNote(loc: Locality? = null) {
        vm.startAdd()
        vm.pickArbitrarySpecies("kjøttmeis")
        if (loc != null) { vm.openLocalityPicker(); vm.pickLocality(loc) }
        vm.save()
    }

    @Test
    fun aPickedLocalityStaysUntilYouMoveAway() {
        standAt(0)
        assertEquals(a, vm.currentLocality())
        vm.openCurrentLocalityPicker()
        vm.pickLocality(b)
        standAt(-40)
        assertEquals(b, vm.currentLocality())
        // A bad fix 60 m away might be a jump, not a move.
        standAt(-60, accuracyM = 50f)
        assertEquals(b, vm.currentLocality())
        standAt(-60)
        assertEquals(a, vm.currentLocality())
    }

    @Test
    fun savingANoteSticksItsLocalityButAnEditDoesNot() {
        standAt(0)
        addNote(b)
        assertEquals(b, vm.currentLocality())
        standAt(-60)
        assertEquals(a, vm.currentLocality())
        // Fixing an old note at B is no sign you're at B now.
        vm.editNote(vm.notes.single())
        vm.dPub = "rettet"
        vm.save()
        assertEquals(a, vm.currentLocality())
    }

    @Test
    fun aNewNoteGetsItsLocalityOnceGpsSettles() {
        vm.startAdd()
        vm.pickArbitrarySpecies("kjøttmeis")
        assertNull(vm.dLoc)
        standAt(0)
        assertEquals(a, vm.dLoc)
    }

    @Test
    fun gpsSettlingKeepsALocalityYouPicked() {
        vm.startAdd()
        vm.pickArbitrarySpecies("kjøttmeis")
        vm.openLocalityPicker()
        vm.pickLocality(b)
        standAt(0)
        assertEquals(b, vm.dLoc)
    }

    @Test
    fun gpsLeavesABatchOverDifferentLocalitiesUnset() {
        standAt(0)
        addNote()
        addNote(b)
        vm.setSelection(vm.notes.map { it.id })
        vm.startBatchEdit()
        assertNull(vm.dLoc)
        standAt(1)
        assertNull(vm.dLoc)
    }

    private companion object {
        const val LAT = 66.0
        const val LON = 2.0
        const val M_PER_DEG = 111_195.0
    }
}
