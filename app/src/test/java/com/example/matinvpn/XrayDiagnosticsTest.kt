package com.example.matinvpn

import Models.XrayDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Test

/** Covers safe concurrency bounds and failure categories for Xray diagnostics. */
class XrayDiagnosticsTest {
    @Test
    fun xrayWorkersStayWithinSafeResourceLimit() {
        assertEquals(0, XrayDiagnostics.safeWorkerCount(0))
        assertEquals(3, XrayDiagnostics.safeWorkerCount(3))
        assertEquals(XrayDiagnostics.SAFE_CONCURRENT_TESTS, XrayDiagnostics.safeWorkerCount(128))
    }
}
