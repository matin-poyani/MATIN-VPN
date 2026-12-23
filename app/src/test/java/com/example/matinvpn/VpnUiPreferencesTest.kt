package com.example.matinvpn

import Models.VpnUiPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnUiPreferencesTest {
    @Test
    fun membershipSuggestionIsShownOnlyOnEveryFifthLaunch() {
        assertFalse(VpnUiPreferences.shouldShowMembershipSuggestion(0L))
        assertFalse(VpnUiPreferences.shouldShowMembershipSuggestion(4L))
        assertTrue(VpnUiPreferences.shouldShowMembershipSuggestion(5L))
        assertFalse(VpnUiPreferences.shouldShowMembershipSuggestion(6L))
        assertTrue(VpnUiPreferences.shouldShowMembershipSuggestion(10L))
    }

    @Test
    fun launchCounterAloneDoesNotMarkInitialServerScanAsAttempted() {
        assertFalse(
            VpnUiPreferences.hasPreviousAppState(
                savedPreferenceKeys = setOf("app_launch_count"),
                hasCachedConfigs = false
            )
        )
        assertTrue(
            VpnUiPreferences.hasPreviousAppState(
                savedPreferenceKeys = setOf("auto_select_fastest"),
                hasCachedConfigs = false
            )
        )
        assertTrue(
            VpnUiPreferences.hasPreviousAppState(
                savedPreferenceKeys = emptySet(),
                hasCachedConfigs = true
            )
        )
    }
}
