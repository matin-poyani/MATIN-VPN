package Models

import android.content.Context
import android.util.Log
import com.example.matinvpn.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Queues privacy-minimal installation and error events until the backend accepts them.
 * Reports contain no device ID, VPN configuration, exception message, or stack trace.
 */
object TelemetryReportRepository {
    private const val TAG = "APP_TELEMETRY"
    private const val PREFS = "anonymous_telemetry"
    private const val ENABLED_KEY = "enabled"
    private const val INSTALL_RECORDED_KEY = "install_event_recorded"
    private const val OUTBOX_KEY = "pending_events"
    private const val MAX_PENDING_EVENTS = 500
    private const val MAX_BATCH_SIZE = 50
    private val uploadLock = Any()

    /** Reporting is enabled on first launch, with a user-visible switch to disable it. */
    fun isEnabled(context: Context): Boolean =
        preferences(context).getBoolean(ENABLED_KEY, true)

    /** Disabling reporting also deletes unsent events from local storage. */
    fun setEnabled(context: Context, enabled: Boolean) {
        val editor = preferences(context).edit().putBoolean(ENABLED_KEY, enabled)
        if (!enabled) {
            editor.remove(OUTBOX_KEY)
        }
        editor.apply()
    }

    /** Adds one event for this app installation; reinstalling can create a new event. */
    fun recordInstallIfNeeded(context: Context) {
        if (!isEnabled(context)) return
        synchronized(this) {
            val prefs = preferences(context)
            if (prefs.getBoolean(INSTALL_RECORDED_KEY, false)) return

            val events = readEvents(prefs.getString(OUTBOX_KEY, null))
            events.put(createEvent(kind = "install"))
            trimEvents(events)
            prefs.edit()
                .putBoolean(INSTALL_RECORDED_KEY, true)
                .putString(OUTBOX_KEY, events.toString())
                .apply()
        }
    }

    /** Stores only a safe exception class name; messages and stack traces stay on-device. */
    fun recordError(context: Context, error: Throwable) {
        if (!isEnabled(context)) return
        synchronized(this) {
            val prefs = preferences(context)
            val events = readEvents(prefs.getString(OUTBOX_KEY, null))
            events.put(
                createEvent(
                    kind = "error",
                    errorType = safeErrorType(error)
                )
            )
            trimEvents(events)
            prefs.edit().putString(OUTBOX_KEY, events.toString()).apply()
        }
    }

    /** Uploads a bounded batch and removes only acknowledged event IDs from the outbox. */
    fun uploadPending(context: Context, apiBaseUrl: String): Boolean = synchronized(uploadLock) {
        if (!isEnabled(context) || !isSecureApiBaseUrl(apiBaseUrl)) return@synchronized false

        val prefs = preferences(context)
        val pending = synchronized(this) { readEvents(prefs.getString(OUTBOX_KEY, null)) }
        if (pending.length() == 0) return@synchronized true

        val count = minOf(pending.length(), MAX_BATCH_SIZE)
        val batch = JSONArray()
        val uploadedIds = HashSet<String>(count)
        repeat(count) { index ->
            val event = pending.getJSONObject(index)
            batch.put(event)
            uploadedIds.add(event.getString("eventId"))
        }

        val connection = try {
            (URL(apiBaseUrl.trimEnd('/') + "/api/telemetry").openConnection() as HttpURLConnection)
                .apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    instanceFollowRedirects = false
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                }
        } catch (error: Exception) {
            Log.w(TAG, "Could not open telemetry endpoint: ${error.javaClass.simpleName}")
            return@synchronized false
        }

        try {
            connection.outputStream.use { output ->
                output.write(JSONObject().put("events", batch).toString().toByteArray(Charsets.UTF_8))
            }
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                Log.w(TAG, "Telemetry upload rejected status=$statusCode")
                return@synchronized false
            }

            synchronized(this) {
                val current = readEvents(prefs.getString(OUTBOX_KEY, null))
                val remaining = JSONArray()
                repeat(current.length()) { index ->
                    val event = current.getJSONObject(index)
                    if (event.optString("eventId") !in uploadedIds) remaining.put(event)
                }
                prefs.edit().putString(OUTBOX_KEY, remaining.toString()).apply()
            }
            true
        } catch (error: Exception) {
            Log.w(TAG, "Telemetry upload failed: ${error.javaClass.simpleName}")
            false
        } finally {
            connection.disconnect()
        }
    }

    internal fun safeErrorType(error: Throwable): String {
        val simpleName = error.javaClass.simpleName
        return simpleName.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,64}")) }
            ?: "UnexpectedError"
    }

    private fun isSecureApiBaseUrl(value: String): Boolean = runCatching {
        URL(value).let {
            it.protocol.equals("https", ignoreCase = true) &&
                it.host.isNotBlank() &&
                it.userInfo == null &&
                it.query == null &&
                it.ref == null
        }
    }.getOrDefault(false)

    private fun createEvent(
        kind: String,
        errorType: String? = null
    ): JSONObject = JSONObject()
        .put("eventId", UUID.randomUUID().toString().replace("-", ""))
        .put("kind", kind)
        .put("appVersion", BuildConfig.VERSION_NAME.take(32))
        .put("androidApi", android.os.Build.VERSION.SDK_INT)
        .put("errorType", errorType ?: JSONObject.NULL)
        .put("observedAtUnixMs", System.currentTimeMillis())

    private fun trimEvents(events: JSONArray) {
        while (events.length() > MAX_PENDING_EVENTS) events.remove(0)
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readEvents(value: String?): JSONArray =
        runCatching { JSONArray(value ?: "[]") }.getOrElse { JSONArray() }
}
