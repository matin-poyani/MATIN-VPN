package Models

import android.content.Context

/** Persists user choices that affect server selection and the first-run scan. */
object VpnUiPreferences {
    private const val PREFERENCES = "vpn_ui_preferences"
    private const val AUTO_SELECT = "auto_select_fastest"
    private const val PREFERRED_COUNTRY = "preferred_country"
    private const val INITIAL_SCAN_ATTEMPTED = "initial_scan_attempted"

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

        val hasPreviousAppState = preferences.all.isNotEmpty() ||
            context.getSharedPreferences("verified_vpn_configs", Context.MODE_PRIVATE)
                .all.isNotEmpty()
        return hasPreviousAppState
    }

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
