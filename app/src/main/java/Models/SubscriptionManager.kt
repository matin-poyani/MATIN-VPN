package Models
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL
import java.nio.charset.StandardCharsets

data class VpnServer(val title: String, val configLink: String)

object SubscriptionManager {

    suspend fun fetchServers(rawUrl: String): List<VpnServer> {
        return withContext(Dispatchers.IO) {
            val serverList = mutableListOf<VpnServer>()
            try {
                Log.d("SUB_MANAGER", "در حال دانلود از لینک: $rawUrl")

                // دانلود فایل از گیت‌هاب
                val rawContent = URL(rawUrl).readText().trim()

                if (rawContent.isEmpty()) {
                    Log.e("SUB_MANAGER", "فایل دانلود شد اما کاملاً خالی بود!")
                    return@withContext emptyList()
                }

                Log.d("SUB_MANAGER", "تعداد کاراکترهای دانلود شده: ${rawContent.length}")
                // چاپ ۵۰ کاراکتر اول برای اینکه ببینیم فایل درست دانلود شده یا کدهای HTML است
                Log.d("SUB_MANAGER", "پیش‌نمایش محتوا: ${rawContent.take(50)}...")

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
                        Log.e("SUB_MANAGER", "خطا در رمزگشایی Base64 (احتمالاً فایل متن سادهِ نامعتبر است)", e)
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

                Log.d("SUB_MANAGER", "عملیات تمام شد. تعداد سرورهای پیدا شده: ${serverList.size}")

            } catch (e: Exception) {
                Log.e("SUB_MANAGER", "خطا در ارتباط با اینترنت یا دانلود", e)
            }
            serverList
        }
    }

    private fun extractServerTitle(link: String, index: Int): String {
        return if (link.contains("#")) {
            link.substringAfterLast("#").replace("%20", " ")
        } else {
            "سرور شماره $index"
        }
    }
}