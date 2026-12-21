package Models
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** One parsed subscription entry plus its display and runtime test metadata. */
data class VpnServer(
    val title: String,
    val configLink: String,
    val configPingMs: Long? = null
)

/** Downloads subscription text and converts supported links into displayable server entries. */
object SubscriptionManager {

    /** Fetches and parses a subscription source, skipping malformed or unsupported links. */
    suspend fun fetchServers(rawUrl: String): List<VpnServer> {
        return withContext(Dispatchers.IO) {
            val serverList = mutableListOf<VpnServer>()
            try {
                val directConfig = rawUrl.trim()
                if (listOf("vless://", "vmess://", "trojan://").any(directConfig::startsWith)) {
                    serverList.add(VpnServer(extractServerTitle(directConfig, 1), directConfig))
                    Log.d("SUB_MANAGER", "Using a single direct VPN config for connection testing")
                    return@withContext serverList
                }

                val sourceHost = runCatching { URL(rawUrl).host }.getOrNull() ?: "invalid"
                Log.d("SUB_MANAGER", "Downloading subscription from host=$sourceHost")

                val connection = URL(rawUrl).openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "application/octet-stream,text/plain,*/*")
                connection.setRequestProperty("User-Agent", "MATINVPN-Android")
                connection.instanceFollowRedirects = true

                val statusCode = connection.responseCode
                if (statusCode !in 200..299) {
                    connection.disconnect()
                    Log.e("SUB_MANAGER", "دریافت اشتراک ناموفق بود. HTTP $statusCode")
                    return@withContext emptyList()
                }

                val rawContent = connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }.trim()
                connection.disconnect()

                if (rawContent.isEmpty()) {
                    Log.e("SUB_MANAGER", "فایل دانلود شد اما کاملاً خالی بود!")
                    return@withContext emptyList()
                }

                Log.d("SUB_MANAGER", "تعداد کاراکترهای دانلود شده: ${rawContent.length}")

                var finalLines = rawContent.lines()

                // بررسی هوشمند: آیا فایل Base64 است یا متن ساده؟
                if (!rawContent.contains("vless://") && !rawContent.contains("vmess://") && !rawContent.contains("trojan://")) {
                    Log.d("SUB_MANAGER", "لینک مستقیمی پیدا نشد، تلاش برای رمزگشایی Base64...")
                    try {
                        val cleanBase64 = rawContent.replace("\\s+".toRegex(), "")
                        val decodedBytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                        val decodedText = String(decodedBytes, StandardCharsets.UTF_8)
                        finalLines = decodedText.lines()
                        Log.d("SUB_MANAGER", "رمزگشایی Base64 موفقیت‌آمیز بود.")
                    } catch (e: Exception) {
                        Log.e("SUB_MANAGER", "Subscription decode failed (${e.javaClass.simpleName})")
                    }
                } else {
                    Log.d("SUB_MANAGER", "فایل به صورت متن ساده (Plain Text) تشخیص داده شد.")
                }

                // استخراج لینک‌ها
                for ((index, line) in finalLines.withIndex()) {
                    val cleanLine = line.trim()

                    // پشتیبانی از Vless, Vmess و Trojan اضافه شد
                    if (cleanLine.startsWith("vless://") || cleanLine.startsWith("vmess://") || cleanLine.startsWith("trojan://")) {
                        val serverName = extractServerTitle(cleanLine, index + 1)
                        serverList.add(VpnServer(title = serverName, configLink = cleanLine))
                    }
                }

                val parsedCount = serverList.size
                val uniqueServers = serverList.distinctBy { configIdentity(it.configLink) }
                serverList.clear()
                serverList.addAll(uniqueServers)
                Log.d(
                    "SUB_MANAGER",
                    "Subscription parsed configs=$parsedCount unique=${serverList.size} duplicates=${parsedCount - serverList.size}"
                )

            } catch (e: Exception) {
                Log.e("SUB_MANAGER", "Subscription download failed (${e.javaClass.simpleName})")
            }
            serverList
        }
    }

    internal fun extractServerTitle(link: String, index: Int): String {
        val vmessName = if (link.startsWith("vmess://", ignoreCase = true)) {
            runCatching {
                val encoded = link.substringAfter("://").substringBefore("#")
                val json = String(
                    java.util.Base64.getDecoder().decode(
                        encoded.replace('-', '+').replace('_', '/')
                    ),
                    StandardCharsets.UTF_8
                )
                org.json.JSONObject(json).optString("ps").takeIf(String::isNotBlank)
            }.getOrNull()
        } else {
            null
        }
        val fragmentName = link.substringAfter("#", "")
            .takeIf(String::isNotBlank)
            ?.let { fragment ->
                runCatching {
                    java.net.URLDecoder.decode(
                        fragment.replace("+", "%2B"),
                        StandardCharsets.UTF_8.name()
                    )
                }.getOrDefault(fragment)
            }
        return vmessName ?: fragmentName ?: "سرور شماره $index"
    }

    /** Normalizes share-link metadata before comparing duplicate server entries. */
    fun configIdentity(link: String): String {
        if (link.startsWith("vmess://", ignoreCase = true)) {
            return runCatching {
                val encoded = link.substringAfter("://").substringBefore("#")
                val decoded = String(
                    Base64.decode(encoded, Base64.DEFAULT or Base64.URL_SAFE),
                    StandardCharsets.UTF_8
                )
                val config = org.json.JSONObject(decoded)
                config.keys().asSequence()
                    .filterNot { it.equals("ps", ignoreCase = true) || it.equals("name", ignoreCase = true) }
                    .sorted()
                    .joinToString("|") { key -> "$key=${config.get(key)}" }
                    .let { "vmess://$it" }
            }.getOrElse { link.substringBefore("#") }
        }

        return runCatching {
            val withoutFragment = link.substringBefore("#")
            val queryStart = withoutFragment.indexOf('?')
            if (queryStart < 0) return@runCatching withoutFragment
            val base = withoutFragment.substring(0, queryStart)
            val query = withoutFragment.substring(queryStart + 1)
                .split('&')
                .filter(String::isNotBlank)
                .map { part ->
                    val separator = part.indexOf('=')
                    val key = if (separator < 0) part else part.substring(0, separator)
                    val value = if (separator < 0) "" else part.substring(separator + 1)
                    URLDecoder.decode(key, StandardCharsets.UTF_8.name()) to
                        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
                }
                .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
                .map { (key, value) -> "$key=$value" }
                .joinToString("&")
            "$base?$query"
        }.getOrElse { link.substringBefore("#") }
    }
}