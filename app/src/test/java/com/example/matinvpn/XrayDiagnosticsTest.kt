package com.example.matinvpn

import Models.XrayDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CancellationException

/** Covers the configured Xray worker bound. Candidate count does not limit scan coverage. */
class XrayDiagnosticsTest {
    @Test
    fun xrayWorkersCanTest128ServersAtOnceWithoutGrowingForLargeSubscriptions() {
        assertEquals(0, XrayDiagnostics.safeWorkerCount(0))
        assertEquals(3, XrayDiagnostics.safeWorkerCount(3))
        assertEquals(128, XrayDiagnostics.safeWorkerCount(128))
        assertEquals(
            XrayDiagnostics.MAX_XRAY_WORKERS,
            XrayDiagnostics.safeWorkerCount(XrayDiagnostics.MAX_CONCURRENT_TESTS + 1)
        )
        assertEquals(128, XrayDiagnostics.safeWorkerCount(1_289))
    }

    @Test
    fun scanDispatcherActuallyRuns128BlockingProbesConcurrently() = runBlocking {
        val started = CountDownLatch(XrayDiagnostics.MAX_XRAY_WORKERS)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val jobs = List(XrayDiagnostics.MAX_XRAY_WORKERS) {
            launch(XrayDiagnostics.scanDispatcher) {
                val current = active.incrementAndGet()
                peak.updateAndGet { currentPeak -> maxOf(currentPeak, current) }
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                active.decrementAndGet()
            }
        }

        val allWorkersStarted = started.await(10, TimeUnit.SECONDS)
        release.countDown()
        jobs.joinAll()

        assertTrue("All Xray workers should start together", allWorkersStarted)
        assertEquals(XrayDiagnostics.MAX_XRAY_WORKERS, peak.get())
    }

    @Test
    fun individualProbeFailuresBecomeResultsWithoutCancellingTheScan() = runBlocking {
        var memoryPressureReported = false
        val ordinaryFailure = XrayDiagnostics.testConfigSafely(
            42L,
            {},
            reportFailure = { _, _ -> }
        ) {
            throw IllegalStateException("probe failed")
        }
        val nativeFailure = XrayDiagnostics.testConfigSafely(
            43L,
            {},
            reportFailure = { _, _ -> }
        ) {
            throw UnsatisfiedLinkError("native core unavailable")
        }
        val memoryFailure = XrayDiagnostics.testConfigSafely(44L, {
            memoryPressureReported = true
        }, reportFailure = { _, _ -> }) {
            throw OutOfMemoryError("test")
        }

        assertEquals("core_error", ordinaryFailure.error)
        assertEquals("native_core_unavailable", nativeFailure.error)
        assertEquals("memory_pressure", memoryFailure.error)
        assertEquals(44L, memoryFailure.tcpPingMs)
        assertTrue(memoryPressureReported)
    }

    @Test
    fun safeProbeDoesNotSwallowCoroutineCancellation() = runBlocking {
        try {
            XrayDiagnostics.testConfigSafely(null, {}) {
                throw CancellationException("cancel scan")
            }
            fail("Cancellation must propagate to the scan")
        } catch (_: CancellationException) {
            // Expected: cancelling the screen must stop its probe workers.
        }
    }
}
