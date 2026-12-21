package com.example.matinvpn

import Models.AppUpdateRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers release-version parsing and update-check throttling decisions. */
class AppUpdateRepositoryTest {
    @Test
    fun comparesReleaseTagsAgainstInstalledVersion() {
        assertTrue(AppUpdateRepository.compareVersions("v1.0.1", "1.0")!! > 0)
        assertEquals(0, AppUpdateRepository.compareVersions("v1.0.0", "1.0"))
        assertTrue(AppUpdateRepository.compareVersions("v2.0.0", "1.9.9")!! > 0)
        assertNull(AppUpdateRepository.compareVersions("latest", "1.0"))
    }

    @Test
    fun updateCheckIsDueOnlyAfterSixHours() {
        val now = 100_000_000L
        assertTrue(AppUpdateRepository.isCheckDueAt(0L, now))
        assertTrue(
            AppUpdateRepository.isCheckDueAt(
                now - AppUpdateRepository.CHECK_INTERVAL_MS - 1,
                now
            )
        )
        assertEquals(
            false,
            AppUpdateRepository.isCheckDueAt(
                now - AppUpdateRepository.CHECK_INTERVAL_MS + 1,
                now
            )
        )
    }
}
