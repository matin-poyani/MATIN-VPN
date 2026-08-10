package com.example.matinvpn.service
import android.annotation.SuppressLint
import android.content.Intent
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import androidx.annotation.RequiresApi
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import org.json.JSONObject
import java.io.File
import java.net.URI

@SuppressLint("VpnServicePolicy")
class MyVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var isRunning = false
    private var coreController: CoreController? = null

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val configLink = intent?.getStringExtra("CONFIG_LINK")

        if (configLink.isNullOrEmpty()) {
            Log.e("VPN_SERVICE", "لینک کانفیگ خالی است! اتصال متوقف شد.")
            stopSelf()
            return START_NOT_STICKY
        }

        Log.d("VPN_SERVICE", "شروع اتصال با لینک: $configLink")
        startVpnConnection(configLink)

        return START_STICKY
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun startVpnConnection(configLink: String) {
        if (isRunning) return

        try {
            // ۱. ساخت فایل کانفیگ JSON از لینک
            val configFile = createXrayConfigFile(configLink)

            // ۲. راه‌اندازی کارت شبکه مجازی و تنظیم پروکسی
            setupTunInterface()

            // ۳. اجرای هسته قدرتمند Xray
            startXrayCore(configFile.absolutePath)

            isRunning = true
            Log.d("VPN_SERVICE", "اتصال VPN و هسته Xray با موفقیت برقرار شد!")

        } catch (e: Exception) {
            Log.e("VPN_SERVICE", "خطا در راه‌اندازی اتصال VPN", e)
            stopVpnConnection()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun setupTunInterface() {
        val builder = Builder()
            .setSession("MyKotlinVpn")
            // ۱. آی‌پی مجازی برای ترافیک IPv4
            .addAddress("26.26.26.1", 24)
            // ۲. این خط جادویی را اضافه کنید: آی‌پی مجازی برای ترافیک IPv6
            .addAddress("fd00:1:2:3:4:5:6:7", 128)

            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)

            // هدایت ترافیک به پورت Xray
            .setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", 10809))
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .setMtu(1500)

        // حالا این دستور بدون خطا اجرا می‌شود و علامت کلید بالا می‌آید!
        vpnInterface = builder.establish()
        Log.d("VPN_SERVICE", "کارت شبکه Tun و پروکسی HTTP با موفقیت ایجاد شد.")
    }

    private fun startXrayCore(configPath: String) {
        try {
            val envPath = applicationContext.filesDir.absolutePath
            Libv2ray.initCoreEnv(envPath, envPath)

            val callback = object : CoreCallbackHandler {
                override fun onEmitStatus(p0: Long, p1: String?): Long {
                    return 0
                }

                override fun shutdown(): Long {
                    return 0
                }

                override fun startup(): Long {
                    return 0
                }
            }

            coreController = Libv2ray.newCoreController(callback)
            coreController?.startLoop(configPath)

            Log.d("VPN_SERVICE", "هسته مدرن Xray فعال شد!")

        } catch (e: Exception) {
            Log.e("VPN_SERVICE", "خطا در اجرای هسته جدید", e)
        }
    }

    private fun createXrayConfigFile(configLink: String): File {
        val file = File(applicationContext.filesDir, "config.json")
        val jsonConfig = buildJsonFromLink(configLink)
        file.writeText(jsonConfig)
        return file
    }

    private fun buildJsonFromLink(link: String): String {
        return try {
            val protocol = link.substringBefore("://").lowercase()

            // هدایت لینک به مترجم مخصوص همان پروتکل
            val outboundJson = when (protocol) {
                "vless" -> parseVless(link)
                "trojan" -> parseTrojan(link)
                "vmess" -> parseVmess(link)
                else -> {
                    Log.e("VPN_SERVICE", "پروتکل $protocol هنوز متصل نشده است.")
                    "{}" // برگرداندن کانفیگ خالی برای جلوگیری از کرش
                }
            }

            // ترکیب تونل داخلی گوشی با کانفیگ سرور خارجی
            """
            {
              "log": { "loglevel": "warning" },
              "inbounds": [
                {
                  "port": 10808,
                  "listen": "127.0.0.1",
                  "protocol": "socks",
                  "settings": { "udp": true }
                },
                {
                  "port": 10809,
                  "listen": "127.0.0.1",
                  "protocol": "http"
                }
              ],
              "outbounds": [
                $outboundJson
              ]
            }
            """.trimIndent()

        } catch (e: Exception) {
            Log.e("VPN_SERVICE", "خطا در ساخت کانفیگ از لینک", e)
            "{}"
        }
    }

    // --- مترجم‌های اختصاصی هر پروتکل ---

    private fun parseVless(link: String): String {
        val uri = URI(link)
        val uuid = uri.userInfo
        val host = uri.host
        val port = uri.port
        return """
        {
          "protocol": "vless",
          "settings": {
            "vnext": [ { "address": "$host", "port": $port, "users": [ { "id": "$uuid", "encryption": "none" } ] } ]
          },
          "streamSettings": { "network": "tcp" }
        }
        """
    }

    private fun parseTrojan(link: String): String {
        val uri = URI(link)
        val password = uri.userInfo
        val host = uri.host
        val port = uri.port
        return """
        {
          "protocol": "trojan",
          "settings": {
            "servers": [ { "address": "$host", "port": $port, "password": "$password" } ]
          },
          "streamSettings": { "network": "tcp" }
        }
        """
    }

    private fun parseVmess(link: String): String {
        // لینک‌های Vmess رمزنگاری‌شده هستند، پس اول باید باز شوند
        val base64Data = link.substringAfter("vmess://")
        val decoded = String(Base64.decode(base64Data, Base64.DEFAULT), Charsets.UTF_8)
        val json = JSONObject(decoded)

        val host = json.optString("add")
        val port = json.optInt("port")
        val uuid = json.optString("id")
        val alterId = json.optInt("aid", 0)

        return """
        {
          "protocol": "vmess",
          "settings": {
            "vnext": [ { "address": "$host", "port": $port, "users": [ { "id": "$uuid", "alterId": $alterId } ] } ]
          },
          "streamSettings": { "network": "tcp" }
        }
        """
    }

    private fun stopVpnConnection() {
        try {
            coreController?.stopLoop()
            coreController = null

            vpnInterface?.close()
            vpnInterface = null

            isRunning = false
            Log.d("VPN_SERVICE", "اتصال VPN متوقف شد.")
        } catch (e: Exception) {
            Log.e("VPN_SERVICE", "خطا در بستن اتصالات", e)
        }
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopVpnConnection()
    }
}