package Models

import android.content.Context

/** Persists user choices that affect server selection and the first-run scan. */
object VpnUiPreferences {
    private const val PREFERENCES = "vpn_ui_preferences"
    private const val AUTO_SELECT = "auto_select_fastest"
    private const val PREFERRED_COUNTRY = "preferred_country"
    private const val INITIAL_SCAN_ATTEMPTED = "initial_scan_attempted"
    private const val APP_LAUNCH_COUNT = "app_launch_count"

    fun recordLaunchAndShouldSuggestMembership(context: Context): Boolean {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val previousCount = preferences.getLong(APP_LAUNCH_COUNT, 0L)
        val launchCount = if (previousCount == Long.MAX_VALUE) 1L else previousCount + 1L
        val saved = preferences.edit().putLong(APP_LAUNCH_COUNT, launchCount).commit()
        if (!saved) {
            android.util.Log.e("VPN_MEMBERSHIP", "Could not persist app launch count")
            return false
        }
        return shouldShowMembershipSuggestion(launchCount)
    }

    internal fun shouldShowMembershipSuggestion(launchCount: Long): Boolean =
        launchCount > 0L && launchCount % 5L == 0L

    fun autoSelectEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(AUTO_SELECT, true)

    fun setAutoSelectEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(AUTO_SELECT, enabled)
            .apply()
    }

    fun preferredCountry(context: Context): String =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(PREFERRED_COUNTRY, "")
            .orEmpty()

    fun setPreferredCountry(context: Context, country: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(PREFERRED_COUNTRY, country)
            .apply()
    }

    fun initialScanAttempted(context: Context): Boolean {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (preferences.contains(INITIAL_SCAN_ATTEMPTED)) {
            return preferences.getBoolean(INITIAL_SCAN_ATTEMPTED, false)
        }

        val hasPreviousAppState = hasPreviousAppState(
            savedPreferenceKeys = preferences.all.keys,
            hasCachedConfigs = context.getSharedPreferences(
                "verified_vpn_configs",
                Context.MODE_PRIVATE
            ).all.isNotEmpty()
        )
        return hasPreviousAppState
    }

    internal fun hasPreviousAppState(
        savedPreferenceKeys: Set<String>,
        hasCachedConfigs: Boolean
    ): Boolean =
        hasCachedConfigs || savedPreferenceKeys.any { it != APP_LAUNCH_COUNT }

    fun markInitialScanAttempted(context: Context) {
        val saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(INITIAL_SCAN_ATTEMPTED, true)
            .commit()
        if (!saved) {
            android.util.Log.e("VPN_DIAG", "Could not persist the initial server scan state")
        }
    }
}
