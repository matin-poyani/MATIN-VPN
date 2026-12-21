package Models

import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Result of checking whether the backend has verified the current Telegram challenge. */
enum class MembershipStatus {
    PENDING,
    MEMBER,
    NOT_MEMBER,
    EXPIRED
}

/** A short-lived backend challenge and the URL used to complete Telegram verification. */
data class MembershipChallenge(
    val id: String,
    val loginUrl: String
)

/** Stores membership state and exchanges short-lived verification challenges with the API. */
object MembershipRepository {
    // Re-enable after the public HTTPS membership API and Telegram bot are configured.
    private const val ENFORCEMENT_ENABLED = false
    private const val TAG = "VPN_MEMBERSHIP"
    private const val ACCESS_PREFERENCES = "vpn_membership_access"
    private const val VERIFIED_KEY = "verified"
    private const val BOOTSTRAP_CONFIG_KEY = "bootstrap_config"
    private const val GATE_VERSION_KEY = "membership_gate_version"

    /** Invalidates old builds that marked every launch as verified without Telegram proof. */
    fun applyGateMigration(context: android.content.Context) {
        val preferences =
            context.getSharedPreferences(ACCESS_PREFERENCES, android.content.Context.MODE_PRIVATE)
        if (preferences.getInt(GATE_VERSION_KEY, 0) >= 1) return
        preferences.edit()
            .remove(VERIFIED_KEY)
            .remove(BOOTSTRAP_CONFIG_KEY)
            .putInt(GATE_VERSION_KEY, 1)
            .apply()
    }

    fun markVerified(context: android.content.Context) {
        context.getSharedPreferences(ACCESS_PREFERENCES, android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean(VERIFIED_KEY, true)
            .remove(BOOTSTRAP_CONFIG_KEY)
            .apply()
    }

    fun clearVerified(context: android.content.Context) {
        context.getSharedPreferences(ACCESS_PREFERENCES, android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean(VERIFIED_KEY, false)
            .apply()
    }

    fun isVerified(context: android.content.Context): Boolean =
        !ENFORCEMENT_ENABLED ||
            context.getSharedPreferences(ACCESS_PREFERENCES, android.content.Context.MODE_PRIVATE)
                .getBoolean(VERIFIED_KEY, false)

    fun allowBootstrapConfig(context: android.content.Context, configLink: String) {
        context.getSharedPreferences(ACCESS_PREFERENCES, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString(BOOTSTRAP_CONFIG_KEY, configLink)
            .apply()
    }

    fun isBootstrapConfigAllowed(context: android.content.Context, configLink: String?): Boolean =
        !configLink.isNullOrBlank() &&
            context.getSharedPreferences(ACCESS_PREFERENCES, android.content.Context.MODE_PRIVATE)
                .getString(BOOTSTRAP_CONFIG_KEY, null) == configLink

    fun createChallenge(apiBaseUrl: String): MembershipChallenge {
        require(apiBaseUrl.startsWith("https://", ignoreCase = true)) {
            "آدرس امن بررسی عضویت تنظیم نشده است."
        }
        val connection = URL("${apiBaseUrl.trimEnd('/')}/api/membership/challenges")
            .openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        connection.doOutput = true
        connection.setRequestProperty("Accept", "application/json")
        connection.outputStream.use { }
        val statusCode = connection.responseCode
        val response = (if (statusCode in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()
            ?.use { it.readText() }
            .orEmpty()
        connection.disconnect()
        if (statusCode !in 200..299) {
            Log.w(TAG, "Challenge request rejected status=$statusCode")
            throw IOException("سرویس بررسی عضویت در دسترس نیست (HTTP $statusCode).")
        }
        val json = JSONObject(response)
        val challengeId = json.optString("challengeId")
        val loginUrl = json.optString("loginUrl")
        if (challengeId.isBlank() || !loginUrl.startsWith("https://", ignoreCase = true)) {
            throw IOException("پاسخ سرویس بررسی عضویت معتبر نیست.")
        }
        return MembershipChallenge(challengeId, loginUrl)
    }

    /** Polls the backend for the result of the user's Telegram login challenge. */
    fun checkChallenge(apiBaseUrl: String, challengeId: String): MembershipStatus {
        val connection = URL(
            "${apiBaseUrl.trimEnd('/')}/api/membership/challenges/$challengeId"
        ).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        connection.setRequestProperty("Accept", "application/json")
        val statusCode = connection.responseCode
        if (statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
            connection.disconnect()
            return MembershipStatus.EXPIRED
        }
        if (statusCode !in 200..299) {
            connection.disconnect()
            throw IOException("بررسی عضویت ناموفق بود (HTTP $statusCode).")
        }
        val response = connection.inputStream.bufferedReader().use { it.readText() }
        connection.disconnect()
        return when (JSONObject(response).optString("status")) {
            "member" -> MembershipStatus.MEMBER
            "not_member" -> MembershipStatus.NOT_MEMBER
            "expired" -> MembershipStatus.EXPIRED
            else -> MembershipStatus.PENDING
        }
    }
}
