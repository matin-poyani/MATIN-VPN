package Models

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/** Aggregated community score displayed beside a tested server. */
data class CommunityServerRanking(
    val sampleCount: Int,
    val successRate: Double,
    val medianLatencyMs: Int?
)

/** Stores opt-in server-test aggregates locally and syncs them with the configured API. */
object ProbeReportRepository {
    private const val TAG = "VPN_REPORT"
    private const val PREFS = "vpn_probe_reports"
    private const val HISTORY_KEY = "local_history"
    private const val OUTBOX_KEY = "pending_reports"
    private const val SHARE_KEY = "share_reports"
    private const val MAX_HISTORY = 500
    private const val MAX_OUTBOX = 500

    /** Produces a stable hash for community ranking without sending a share link. */
    fun serverId(configLink: String): String {
        val identity = SubscriptionManager.configIdentity(configLink)
        return MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    fun networkType(context: Context): String {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = (listOfNotNull(connectivity.activeNetwork) + connectivity.allNetworks)
            .distinct()
            .mapNotNull(connectivity::getNetworkCapabilities)
        return when {
            capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } -> "wifi"
            capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } -> "mobile"
            else -> "other"
        }
    }

    fun sharingEnabled(context: Context): Boolean =
        preferences(context).getBoolean(SHARE_KEY, false)

    fun setSharingEnabled(context: Context, enabled: Boolean) {
        val editor = preferences(context).edit().putBoolean(SHARE_KEY, enabled)
        if (!enabled) editor.remove(OUTBOX_KEY)
        editor.apply()
    }

    /** Stores a deduplicated local probe result and queues it only after user opt-in. */
    fun record(
        context: Context,
        configLink: String,
        networkType: String,
        success: Boolean,
        latencyMs: Long?
    ) {
        val id = serverId(configLink)
        val report = JSONObject()
            .put("reportId", UUID.randomUUID().toString().replace("-", ""))
            .put("serverId", id)
            .put("networkType", networkType)
            .put("success", success)
            .put("latencyMs", if (success) latencyMs?.coerceIn(0L, 120_000L) else JSONObject.NULL)
            .put("observedAtUnixMs", System.currentTimeMillis())
        synchronized(this) {
            val prefs = preferences(context)
            val history = readArray(prefs.getString(HISTORY_KEY, null))
            val now = System.currentTimeMillis()
            val duplicate = (history.length() - 1 downTo 0).any { index ->
                val old = history.optJSONObject(index)
                old != null &&
                    old.optString("serverId") == id &&
                    old.optString("networkType") == networkType &&
                    now - old.optLong("recordedAt") < 5 * 60 * 1000L
            }
            if (duplicate) return
            history.put(JSONObject(report.toString()).put("recordedAt", now))
            while (history.length() > MAX_HISTORY) history.remove(0)
            val editor = prefs.edit().putString(HISTORY_KEY, history.toString())
            if (prefs.getBoolean(SHARE_KEY, false)) {
                val outbox = readArray(prefs.getString(OUTBOX_KEY, null))
                outbox.put(report)
                while (outbox.length() > MAX_OUTBOX) outbox.remove(0)
                editor.putString(OUTBOX_KEY, outbox.toString())
            }
            editor.apply()
        }
    }

    fun localHistoryCount(context: Context): Int =
        readArray(preferences(context).getString(HISTORY_KEY, null)).length()

    /** Sends a small batch to the backend and removes entries only after acknowledgement. */
    fun uploadPending(context: Context, apiBaseUrl: String): Boolean {
        if (!sharingEnabled(context) || apiBaseUrl.isBlank()) return false
        val prefs = preferences(context)
        val pending = synchronized(this) { readArray(prefs.getString(OUTBOX_KEY, null)) }
        if (pending.length() == 0) return true

        val count = minOf(pending.length(), 50)
        val reports = JSONArray()
        repeat(count) { index -> reports.put(pending.getJSONObject(index)) }
        return try {
            val endpoint = apiBaseUrl.trimEnd('/') + "/api/reports"
            val connection = URL(endpoint).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { output ->
                output.write(JSONObject().put("reports", reports).toString().toByteArray(Charsets.UTF_8))
            }
            val statusCode = connection.responseCode
            connection.disconnect()
            if (statusCode !in 200..299) {
                Log.w(TAG, "Report upload rejected status=$statusCode")
                false
            } else {
                synchronized(this) {
                    val current = readArray(prefs.getString(OUTBOX_KEY, null))
                    val remaining = JSONArray()
                    for (index in count until current.length()) remaining.put(current.getJSONObject(index))
                    prefs.edit().putString(OUTBOX_KEY, remaining.toString()).apply()
                }
                true
            }
        } catch (error: Exception) {
            Log.w(TAG, "Report upload failed cause=${error.javaClass.simpleName}")
            false
        }
    }

    fun fetchRankings(context: Context, apiBaseUrl: String): Map<String, CommunityServerRanking> {
        if (apiBaseUrl.isBlank()) return emptyMap()
        return try {
            val endpoint = apiBaseUrl.trimEnd('/') +
                "/api/reports?network=${networkType(context)}"
            val connection = URL(endpoint).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            if (connection.responseCode !in 200..299) {
                connection.disconnect()
                return emptyMap()
            }
            val payload = connection.inputStream.bufferedReader().use { it.readText() }
            connection.disconnect()
            val rows = JSONArray(payload)
            buildMap {
                repeat(rows.length()) { index ->
                    val row = rows.getJSONObject(index)
                    put(
                        row.getString("serverId"),
                        CommunityServerRanking(
                            sampleCount = row.getInt("sampleCount"),
                            successRate = row.getDouble("successRate"),
                            medianLatencyMs = if (row.isNull("medianLatencyMs")) null
                            else row.getInt("medianLatencyMs")
                        )
                    )
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Community ranking fetch failed cause=${error.javaClass.simpleName}")
            emptyMap()
        }
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readArray(value: String?): JSONArray =
        runCatching { JSONArray(value ?: "[]") }.getOrElse { JSONArray() }
}
