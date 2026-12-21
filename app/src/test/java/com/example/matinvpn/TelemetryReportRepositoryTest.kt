package com.example.matinvpn

import Models.TelemetryReportRepository
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ensures automatic telemetry keeps exception details out of uploaded error summaries. */
class TelemetryReportRepositoryTest {
    @Test
    fun errorSummaryContainsOnlyTheExceptionType() {
        val error = IllegalStateException("vpn://private-user:secret@example.invalid")

        assertEquals("IllegalStateException", TelemetryReportRepository.safeErrorType(error))
    }

    @Test
    fun errorSummaryFallsBackForAnAnonymousExceptionClass() {
        val error = object : RuntimeException("private message") {}

        assertEquals("UnexpectedError", TelemetryReportRepository.safeErrorType(error))
    }
}
