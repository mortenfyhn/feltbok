package io.github.mortenfyhn.feltbok

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The iOS map's layer-rebuild pacing (collectPacedRebuilds), on a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class) // testScheduler.currentTime
class RebuildPacingTest {
    private class View(val bounds: DoubleArray, val zoom: Double)

    private val here = doubleArrayOf(63.0, 10.0, 63.1, 10.1)
    private val elsewhere = doubleArrayOf(66.0, 14.0, 66.1, 14.1)

    /** A rebuild at virtual time [at]; each covers the view padded by a degree. */
    private class Rebuild(val at: Long, val zoom: Double, val key: String)

    private suspend fun TestScope.collect(views: Flow<Pair<View?, String>>): List<Rebuild> {
        val out = ArrayList<Rebuild>()
        views.collectPacedRebuilds(bounds = { it.bounds }, zoom = { it.zoom }) { v, key ->
            out += Rebuild(testScheduler.currentTime, v.zoom, key)
            val b = v.bounds
            doubleArrayOf(b[0] - 1, b[1] - 1, b[2] + 1, b[3] + 1)
        }
        return out
    }

    /** A one-second pinch from zoom 14 to 16, a frame every 16 ms, then the map rests. */
    private val pinch = flow {
        for (i in 0..60) {
            emit(View(here, 14.0 + 2.0 * i / 60) to "k")
            delay(16)
        }
    }

    @Test
    fun aPinchRebuildsWhileItLasts() = runTest {
        val rebuilds = collect(pinch)
        // Not only at the start and once it settles: the colours and decluttering follow the pinch.
        val during = rebuilds.filter { it.at in 1 until 60 * 16 }
        assertTrue("rebuilds during the pinch: ${rebuilds.map { it.at }}", during.size >= 4)
        // ...but paced, so an older iPhone keeps up (the first is the map opening, not a zoom).
        rebuilds.drop(1).zipWithNext().forEach { (a, b) -> assertTrue(b.at - a.at >= ZOOM_REBUILD_GAP_MS) }
        assertEquals(16.0, rebuilds.last().zoom, 1e-9)
    }

    @Test
    fun aPanWithinTheBuiltAreaDoesNotRebuild() = runTest {
        val nudged = doubleArrayOf(63.05, 10.05, 63.15, 10.15)
        val rebuilds = collect(flow { emit(View(here, 14.0) to "k"); emit(View(nudged, 14.0) to "k") })
        assertEquals(1, rebuilds.size)
    }

    @Test
    fun aSlightZoomStillRebuilds() = runTest {
        // A size-based colour can flip on any zoom, however small; the map at rest must match Android.
        val rebuilds = collect(flow { emit(View(here, 14.0) to "k"); emit(View(here, 14.05) to "k") })
        assertEquals(listOf(14.0, 14.05), rebuilds.map { it.zoom })
    }

    @Test
    fun aNewPickOrLeavingTheBuiltAreaRebuilds() = runTest {
        val rebuilds = collect(
            flow {
                emit(View(here, 14.0) to "k")
                delay(16)
                emit(View(here, 14.0) to "picked")
                delay(16)
                emit(View(elsewhere, 14.0) to "picked")
            },
        )
        assertEquals(listOf("k", "picked", "picked"), rebuilds.map { it.key })
    }

    @Test
    fun nothingIsBuiltBeforeTheMapIsLaidOut() = runTest {
        assertEquals(0, collect(flow { emit(null to "k") }).size)
    }
}
