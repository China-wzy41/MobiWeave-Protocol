package com.mobiweave.phone.location

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FreshLocationRequestTest {
    private val now = 100_000_000_000L
    private fun fix(ageNanos: Long = 0) = PhoneLocation(30.2, 120.1, 1_800_000_000_000, now - ageNanos, 8f, "gps")

    private class Provider : LocationProvider {
        lateinit var callback: (PhoneLocation?) -> Unit
        var cancelled = 0
        override fun request(callback: (PhoneLocation?) -> Unit): () -> Unit {
            this.callback = callback
            return { cancelled++ }
        }
    }

    @Test fun freshAndBoundaryAgeAccepted() {
        assertTrue(fix().usable(now))
        assertTrue(fix(30_000_000_000L).usable(now))
        assertFalse(fix(30_000_000_001L).usable(now))
    }

    @Test fun invalidCoordinatesAndTimesRejected() {
        for (f in listOf(fix().copy(latitude = Double.NaN), fix().copy(longitude = Double.POSITIVE_INFINITY),
            fix().copy(latitude = 90.01), fix().copy(longitude = -180.01),
            fix().copy(sampledAtMs = 0), fix().copy(elapsedRealtimeNanos = 0), fix(-1))) {
            assertFalse(f.usable(now))
        }
    }

    @Test fun wallClockDoesNotMakeOldSampleFresh() {
        assertFalse(fix(31_000_000_000L).copy(sampledAtMs = Long.MAX_VALUE).usable(now))
    }

    @Test fun noProvidersReturnsUnavailable() = runTest {
        assertEquals(LocationOutcome.Unavailable, FreshLocationRequest({ now }).await(emptyList()))
    }

    @Test fun firstFreshResultCancelsBothProvidersAndPreservesSample() = runTest {
        val a = Provider(); val b = Provider()
        val task = async { FreshLocationRequest({ now }).await(listOf(a, b)) }
        runCurrent()
        val sample = fix(3_000_000_000)
        b.callback(sample)
        assertEquals(LocationOutcome.Fix(sample), task.await())
        assertEquals(1, a.cancelled); assertEquals(1, b.cancelled)
        a.callback(fix()) // Late callback must not resume an already completed request.
    }

    @Test fun staleProviderDoesNotHideFreshOtherProvider() = runTest {
        val a = Provider(); val b = Provider()
        val task = async { FreshLocationRequest({ now }).await(listOf(a, b)) }
        runCurrent()
        a.callback(fix(60_000_000_000))
        assertFalse(task.isCompleted)
        b.callback(fix())
        assertTrue(task.await() is LocationOutcome.Fix)
    }

    @Test fun allNullOrStaleResultsAreUnavailable() = runTest {
        val a = Provider(); val b = Provider()
        val task = async { FreshLocationRequest({ now }).await(listOf(a, b)) }
        runCurrent()
        a.callback(null); b.callback(fix(60_000_000_000))
        assertEquals(LocationOutcome.Unavailable, task.await())
        assertEquals(1, a.cancelled); assertEquals(1, b.cancelled)
    }

    @Test fun timeoutReleasesEveryProvider() = runTest {
        val a = Provider(); val b = Provider()
        val task = async { FreshLocationRequest({ now }, 20_000).await(listOf(a, b)) }
        assertEquals(LocationOutcome.TimedOut, task.await())
        assertEquals(20_000L, testScheduler.currentTime)
        assertEquals(1, a.cancelled); assertEquals(1, b.cancelled)
    }

    @Test fun cancellationReleasesEveryProvider() = runTest {
        val a = Provider(); val b = Provider()
        val task = async { FreshLocationRequest({ now }).await(listOf(a, b)) }
        runCurrent(); task.cancelAndJoin()
        assertTrue(task.isCancelled)
        assertEquals(1, a.cancelled); assertEquals(1, b.cancelled)
    }

    @Test fun permissionFailureFromOneProviderStillTriesOther() = runTest {
        val unavailable = LocationProvider { throw SecurityException("revoked") }
        val good = LocationProvider { callback -> callback(fix()); {} }
        assertTrue(FreshLocationRequest({ now }).await(listOf(unavailable, good)) is LocationOutcome.Fix)
    }

    @Test fun immediateResultAlsoReleasesItsSubscription() = runTest {
        var cancelled = false
        val immediate = LocationProvider { callback -> callback(fix()); { cancelled = true } }
        assertTrue(FreshLocationRequest({ now }).await(listOf(immediate)) is LocationOutcome.Fix)
        assertTrue(cancelled)
    }

    @Test fun duplicateCallbackCannotFinishBeforeOtherProvider() = runTest {
        val a = Provider(); val b = Provider()
        val task = async { FreshLocationRequest({ now }).await(listOf(a, b)) }
        runCurrent(); a.callback(null); a.callback(null)
        assertFalse(task.isCompleted)
        b.callback(fix())
        assertTrue(task.await() is LocationOutcome.Fix)
    }
}
