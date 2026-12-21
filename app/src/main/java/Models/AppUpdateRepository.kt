package Models

import android.content.Context
import com.example.matinvpn.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Metadata for the newest release that must be installed before VPN use continues. */
data class RequiredAppUpdate(
    val version: String,
    val releaseUrl: String,
    val apkUrl: String,
    val notes: String
)

/** Checks GitHub Releases, enforces required updates, and safely downloads release APKs. */
object AppUpdateRepository {
    private const val RELEASE_API =
        "https://api.github.com/repos/matin-poyani/MATIN-VPN/releases/latest"
    private const val PREFERENCES = "required_app_update"
    private const val CHECK_PENDING = "check_pending"
    private const val VERSION = "version"
    private const val RELEASE_URL = "release_url"
    private const val APK_URL = "apk_url"
    private const val NOTES = "notes"
    private const val LAST_CHECKED_AT = "last_checked_at"
    private const val NOTIFIED_VERSION = "notified_version"
    const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val MAX_APK_BYTES = 250L * 1024L * 1024L

    fun setCheckPending(context: Context, pending: Boolean) {
        preferences(context).edit().putBoolean(CHECK_PENDING, pending).apply()
    }

    fun isVpnBlocked(context: Context): Boolean {
        if (isCheckPending(context)) return true
        return isUpdateRequired(context)
    }

    fun isCheckPending(context: Context): Boolean =
        preferences(context).getBoolean(CHECK_PENDING, false)

    fun isCheckDue(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val lastChecked = preferences(context).getLong(LAST_CHECKED_AT, 0L)
        return isCheckDueAt(lastChecked, now)
    }

    internal fun isCheckDueAt(lastChecked: Long, now: Long): Boolean =
        lastChecked <= 0L || now < lastChecked || now - lastChecked >= CHECK_INTERVAL_MS

    fun isUpdateRequired(context: Context): Boolean {
        val preferences = preferences(context)
        val requiredVersion = preferences.getString(VERSION, null) ?: return false
        return isNewerVersion(requiredVersion, BuildConfig.VERSION_NAME)
    }

    fun notificationSent(context: Context, version: String): Boolean =
        preferences(context).getString(NOTIFIED_VERSION, null) == version

    fun markNotificationSent(context: Context, version: String) {
        preferences(context).edit().putString(NOTIFIED_VERSION, version).apply()
    }

    fun requiredUpdate(context: Context): RequiredAppUpdate? {
        val preferences = preferences(context)
        val version = preferences.getString(VERSION, null) ?: return null
        if (!isNewerVersion(version, BuildConfig.VERSION_NAME)) return null
        val releaseUrl = preferences.getString(RELEASE_URL, null) ?: return null
        val apkUrl = preferences.getString(APK_URL, null) ?: return null
        return RequiredAppUpdate(
            version = version,
            releaseUrl = releaseUrl,
            apkUrl = apkUrl,
            notes = preferences.getString(NOTES, "").orEmpty()
        )
    }

    @Throws(IOException::class)
    /** Fetches and validates the latest release, then stores any mandatory update locally. */
    fun checkLatest(context: Context): RequiredAppUpdate? {
        val connection = URL(RELEASE_API).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 6_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "MATIN-VPN-Android")

        try {
            val statusCode = connection.responseCode
            if (statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
                markChecked(context)
                return requiredUpdate(context)
            }
            if (statusCode !in 200..299) {
                throw IOException("GitHub update check returned HTTP $statusCode")
            }

            val release = connection.inputStream.bufferedReader().use {
                JSONObject(it.readText())
            }
            val tag = release.optString("tag_name")
            if (compareVersions(tag, BuildConfig.VERSION_NAME)?.let { it > 0 } != true) {
                clearRequiredUpdate(context)
                markChecked(context)
                return null
            }

            val assets = release.optJSONArray("assets")
                ?: throw IOException("GitHub release has no assets")
            val apkUrl = (0 until assets.length())
                .asSequence()
                .map { assets.getJSONObject(it) }
                .firstOrNull {
                    it.optString("name").endsWith(".apk", ignoreCase = true)
                }
                ?.optString("browser_download_url")
                ?.takeIf(::isRepositoryReleaseUrl)
                ?: throw IOException("GitHub release has no valid APK download")
            val releaseUrl = release.optString("html_url")
                .takeIf(::isRepositoryPageUrl)
                ?: throw IOException("GitHub release URL is invalid")

            val update = RequiredAppUpdate(
                version = tag,
                releaseUrl = releaseUrl,
                apkUrl = apkUrl,
                notes = release.optString("body").take(4_000)
            )
            saveRequiredUpdate(context, update)
            markChecked(context)
            return update
        } finally {
            connection.disconnect()
        }
    }

    @Throws(IOException::class)
    /** Downloads only an APK asset hosted by this project's official GitHub Releases. */
    fun downloadUpdate(context: Context, update: RequiredAppUpdate): File {
        if (!isRepositoryReleaseUrl(update.apkUrl)) {
            throw IOException("Update download URL is not an official repository release asset")
        }

        val updatesDirectory = File(context.cacheDir, "updates")
        if (!updatesDirectory.exists() && !updatesDirectory.mkdirs()) {
            throw IOException("Could not create update download directory")
        }
        val safeVersion = update.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destination = File(updatesDirectory, "matin-vpn-$safeVersion.apk")
        if (
            destination.isFile &&
            destination.length() in 1..MAX_APK_BYTES &&
            isZipFile(destination)
        ) {
            return destination
        }
        if (destination.exists() && !destination.delete()) {
            throw IOException("Could not remove an invalid cached update APK")
        }
        val temporaryFile = File(updatesDirectory, "$safeVersion.apk.part")
        val connection = URL(update.apkUrl).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "MATIN-VPN-Android")

        try {
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                throw IOException("GitHub APK download returned HTTP $statusCode")
            }
            val expectedSize = connection.contentLengthLong
            if (expectedSize > MAX_APK_BYTES) throw IOException("Update APK exceeds the size limit")

            var downloadedBytes = 0L
            connection.inputStream.use { input ->
                FileOutputStream(temporaryFile).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloadedBytes += read
                        if (downloadedBytes > MAX_APK_BYTES) {
                            throw IOException("Update APK exceeds the size limit")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (downloadedBytes == 0L || !isZipFile(temporaryFile)) {
                throw IOException("Downloaded update is not a valid APK archive")
            }
            if (destination.exists() && !destination.delete()) {
                throw IOException("Could not replace the previous update download")
            }
            if (!temporaryFile.renameTo(destination)) {
                throw IOException("Could not finalize the update download")
            }
            return destination
        } catch (error: Exception) {
            temporaryFile.delete()
            if (error is IOException) throw error
            throw IOException("Update download failed", error)
        } finally {
            connection.disconnect()
        }
    }

    internal fun compareVersions(candidate: String, current: String): Int? {
        fun components(value: String): List<Int>? {
            val match = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:[-+].*)?$""")
                .matchEntire(value.trim()) ?: return null
            return (1..3).map { index ->
                match.groups[index]?.value?.toIntOrNull() ?: 0
            }
        }

        val candidateParts = components(candidate) ?: return null
        val currentParts = components(current) ?: return null
        for (index in candidateParts.indices) {
            val comparison = candidateParts[index].compareTo(currentParts[index])
            if (comparison != 0) return comparison
        }
        return 0
    }

    private fun isNewerVersion(candidate: String, current: String): Boolean =
        compareVersions(candidate, current)?.let { it > 0 } == true

    private fun isRepositoryReleaseUrl(value: String): Boolean = runCatching {
        val url = URL(value)
        url.protocol == "https" &&
            url.host.equals("github.com", ignoreCase = true) &&
            url.path.startsWith("/matin-poyani/MATIN-VPN/releases/download/")
    }.getOrDefault(false)

    private fun isRepositoryPageUrl(value: String): Boolean = runCatching {
        val url = URL(value)
        url.protocol == "https" &&
            url.host.equals("github.com", ignoreCase = true) &&
            url.path.startsWith("/matin-poyani/MATIN-VPN/releases/")
    }.getOrDefault(false)

    private fun saveRequiredUpdate(context: Context, update: RequiredAppUpdate) {
        preferences(context).edit()
            .putString(VERSION, update.version)
            .putString(RELEASE_URL, update.releaseUrl)
            .putString(APK_URL, update.apkUrl)
            .putString(NOTES, update.notes)
            .apply()
    }

    private fun clearRequiredUpdate(context: Context) {
        preferences(context).edit()
            .remove(VERSION)
            .remove(RELEASE_URL)
            .remove(APK_URL)
            .remove(NOTES)
            .apply()
    }

    private fun markChecked(context: Context) {
        preferences(context).edit()
            .putLong(LAST_CHECKED_AT, System.currentTimeMillis())
            .apply()
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun isZipFile(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            input.read() == 'P'.code && input.read() == 'K'.code
        }
    }.getOrDefault(false)
}
