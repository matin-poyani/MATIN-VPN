package Models

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/** Parses supported share links and creates the matching local-inbound Xray JSON config. */
object XrayConfigBuilder {
    /** Parsed remote endpoint used for server selection and TCP reachability checks. */
    data class Endpoint(val host: String, val port: Int)

    fun endpoint(link: String): Endpoint? {
        return try {
            build(link)
            when (link.substringBefore("://").lowercase()) {
                "vless", "trojan" -> {
                    val uri = URI(link)
                    val port = uri.port.takeIf { it in 1..65535 } ?: return null
                    val host = uri.host ?: return null
                    Endpoint(host, port)
                }
                "vmess" -> {
                    val decoded = String(
                        Base64.decode(link.substringAfter("vmess://"), Base64.DEFAULT),
                        Charsets.UTF_8
                    )
                    val json = JSONObject(decoded)
                    val host = json.optString("add").takeIf { it.isNotBlank() } ?: return null
                    val port = json.optInt("port").takeIf { it in 1..65535 } ?: return null
                    Endpoint(host, port)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Validates the protocol link and returns a single-outbound config for this VPN session. */
    fun build(link: String, socksPort: Int = 10808): String {
        require(socksPort in 1..65535) { "Invalid SOCKS port" }
        val outboundJson = when (link.substringBefore("://").lowercase()) {
            "vless" -> parseVless(link)
            "trojan" -> parseTrojan(link)
            "vmess" -> parseVmess(link)
            else -> throw IllegalArgumentException("Unsupported VPN protocol")
        }

        return JSONObject()
            .put("log", JSONObject().put("loglevel", "none"))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("port", socksPort)
                        .put("listen", "127.0.0.1")
                        .put("protocol", "socks")
                        .put("settings", JSONObject().put("udp", true))
                )
            )
            .put("outbounds", JSONArray().put(JSONObject(outboundJson)))
            .toString()
    }

    private fun parseVless(link: String): String {
        val uri = URI(link)
        val host = requireNotNull(uri.host) { "Invalid VLESS host" }
        val port = uri.port.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("Invalid VLESS port")
        val userId = requireNotNull(uri.userInfo) { "Missing VLESS user id" }
        val params = parseQuery(uri.rawQuery)
        val streamSettings = createStreamSettings(
            params["type"] ?: "tcp",
            params,
            host,
            params["headerType"]
        )

        val user = JSONObject()
            .put("id", userId)
            .put("encryption", params["encryption"] ?: "none")
        params["flow"]?.takeIf { it.isNotBlank() }?.let { user.put("flow", it) }

        when (params["security"]?.lowercase()) {
            "reality" -> {
                require(streamSettings.optString("network") in setOf("tcp", "grpc", "splithttp")) {
                    "Reality is not supported with this transport"
                }
                val publicKey = params["pbk"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing Reality public key")
                val serverName = params["sni"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing Reality SNI")
                val realitySettings = JSONObject()
                    .put("serverName", serverName)
                    .put("fingerprint", params["fp"]?.takeIf { it.isNotBlank() } ?: "chrome")
                    .put("publicKey", publicKey)
                params["sid"]?.takeIf { it.isNotBlank() }?.let { realitySettings.put("shortId", it) }
                params["spx"]?.takeIf { it.isNotBlank() }?.let { realitySettings.put("spiderX", it) }
                streamSettings.put("security", "reality").put("realitySettings", realitySettings)
            }
            "tls" -> streamSettings
                .put("security", "tls")
                .put("tlsSettings", createTlsSettings(params, host))
            null, "", "none" -> Unit
            else -> throw IllegalArgumentException("Unsupported VLESS security")
        }

        return JSONObject()
            .put("protocol", "vless")
            .put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(
                        JSONObject()
                            .put("address", host)
                            .put("port", port)
                            .put("users", JSONArray().put(user))
                    )
                )
            )
            .put("streamSettings", streamSettings)
            .toString()
    }

    private fun parseTrojan(link: String): String {
        val uri = URI(link)
        val host = requireNotNull(uri.host) { "Invalid Trojan host" }
        val port = uri.port.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("Invalid Trojan port")
        val password = requireNotNull(uri.userInfo) { "Missing Trojan password" }
        val params = parseQuery(uri.rawQuery)
        val streamSettings = createStreamSettings(
            params["type"] ?: "tcp",
            params,
            host,
            params["headerType"]
        )

        when ((params["security"] ?: "tls").lowercase()) {
            "", "none" -> Unit
            "tls" -> streamSettings
                .put("security", "tls")
                .put("tlsSettings", createTlsSettings(params, host))
            else -> throw IllegalArgumentException("Unsupported Trojan security")
        }

        return JSONObject()
            .put("protocol", "trojan")
            .put(
                "settings",
                JSONObject().put(
                    "servers",
                    JSONArray().put(
                        JSONObject()
                            .put("address", host)
                            .put("port", port)
                            .put("password", password)
                    )
                )
            )
            .put("streamSettings", streamSettings)
            .toString()
    }

    private fun parseVmess(link: String): String {
        val decoded = String(
            Base64.decode(link.substringAfter("vmess://"), Base64.DEFAULT),
            Charsets.UTF_8
        )
        val json = JSONObject(decoded)
        val host = json.optString("add").takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing VMess host")
        val port = json.optInt("port").takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("Invalid VMess port")
        val userId = json.optString("id").takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing VMess user id")

        val params = mutableMapOf<String, String>()
        listOf("host", "path", "serviceName", "authority", "mode", "sni", "serverName", "fp", "alpn",
            "allowInsecure", "insecure", "pbk", "sid", "spx").forEach { key ->
            json.optString(key).takeIf { it.isNotBlank() && it != "null" }?.let { params[key] = it }
        }
        val streamSettings = createStreamSettings(
            json.optString("net", "tcp").ifBlank { "tcp" },
            params,
            host,
            json.optString("type").takeIf { it.isNotBlank() && it != "null" }
        )

        val user = JSONObject()
            .put("id", userId)
            .put("alterId", json.optInt("aid", 0))
            .put("security", json.optString("scy").takeIf { it.isNotBlank() && it != "null" } ?: "auto")

        when (json.optString("tls").lowercase()) {
            "", "none" -> Unit
            "tls", "1" -> streamSettings
                .put("security", "tls")
                .put(
                    "tlsSettings",
                    createTlsSettings(
                        params + ("serverName" to (params["sni"] ?: params["serverName"] ?: params["host"] ?: host)),
                        host
                    )
                )
            "reality" -> {
                require(streamSettings.optString("network") in setOf("tcp", "grpc", "splithttp")) {
                    "Reality is not supported with this transport"
                }
                val publicKey = params["pbk"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing Reality public key")
                val realitySettings = JSONObject()
                    .put("serverName", params["sni"]?.takeIf { it.isNotBlank() } ?: host)
                    .put("fingerprint", params["fp"]?.takeIf { it.isNotBlank() } ?: "chrome")
                    .put("publicKey", publicKey)
                params["sid"]?.takeIf { it.isNotBlank() }?.let { realitySettings.put("shortId", it) }
                params["spx"]?.takeIf { it.isNotBlank() }?.let { realitySettings.put("spiderX", it) }
                streamSettings.put("security", "reality").put("realitySettings", realitySettings)
            }
            else -> throw IllegalArgumentException("Unsupported VMess security")
        }

        return JSONObject()
            .put("protocol", "vmess")
            .put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(
                        JSONObject()
                            .put("address", host)
                            .put("port", port)
                            .put("users", JSONArray().put(user))
                    )
                )
            )
            .put("streamSettings", streamSettings)
            .toString()
    }

    private fun createStreamSettings(
        requestedNetwork: String,
        params: Map<String, String>,
        fallbackHost: String,
        tcpHeaderType: String?
    ): JSONObject {
        val network = when (requestedNetwork.lowercase()) {
            "tcp", "raw" -> "tcp"
            "ws", "websocket" -> "ws"
            "grpc" -> "grpc"
            "httpupgrade" -> "httpupgrade"
            "xhttp", "splithttp" -> "splithttp"
            else -> throw IllegalArgumentException("Unsupported transport")
        }
        val streamSettings = JSONObject().put("network", network)

        when (network) {
            "tcp" -> when (tcpHeaderType?.lowercase()) {
                null, "", "none", "tcp" -> Unit
                "http" -> streamSettings.put(
                    "tcpSettings",
                    JSONObject().put("header", JSONObject().put("type", "http"))
                )
                else -> throw IllegalArgumentException("Unsupported TCP header type")
            }
            "ws" -> {
                val settings = JSONObject().put("path", params["path"]?.takeIf { it.isNotBlank() } ?: "/")
                params["host"]?.takeIf { it.isNotBlank() }?.let { host ->
                    settings.put("headers", JSONObject().put("Host", host))
                }
                streamSettings.put("wsSettings", settings)
            }
            "grpc" -> {
                val settings = JSONObject()
                (params["serviceName"] ?: params["path"])
                    ?.takeIf { it.isNotBlank() }?.let { settings.put("serviceName", it) }
                params["authority"]?.takeIf { it.isNotBlank() }?.let { settings.put("authority", it) }
                val mode = params["mode"]?.lowercase()
                if (mode == "multi" || mode == "multimode") {
                    settings.put("multiMode", true)
                }
                streamSettings.put("grpcSettings", settings)
            }
            "httpupgrade" -> {
                val settings = JSONObject()
                params["path"]?.takeIf { it.isNotBlank() }?.let { settings.put("path", it) }
                params["host"]?.takeIf { it.isNotBlank() }?.let { settings.put("host", it) }
                streamSettings.put("httpupgradeSettings", settings)
            }
            "splithttp" -> {
                val settings = JSONObject()
                params["path"]?.takeIf { it.isNotBlank() }?.let { settings.put("path", it) }
                params["host"]?.takeIf { it.isNotBlank() }?.let { settings.put("host", it) }
                params["mode"]?.takeIf { it.isNotBlank() }?.let { settings.put("mode", it) }
                streamSettings.put("splithttpSettings", settings)
            }
        }
        return streamSettings
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        return rawQuery.orEmpty()
            .split('&')
            .filter { it.isNotBlank() }
            .associate { item ->
                val key = URLDecoder.decode(item.substringBefore('='), Charsets.UTF_8.name())
                val value = URLDecoder.decode(item.substringAfter('=', ""), Charsets.UTF_8.name())
                key to value
            }
    }

    private fun createTlsSettings(params: Map<String, String>, fallbackHost: String): JSONObject {
        requireTlsCertificateValidation(params)
        val serverName = params["sni"]?.takeIf { it.isNotBlank() }
            ?: params["serverName"]?.takeIf { it.isNotBlank() }
            ?: fallbackHost
        val tlsSettings = JSONObject().put("serverName", serverName)
        params["fp"]?.takeIf { it.isNotBlank() }?.let { tlsSettings.put("fingerprint", it) }
        params["alpn"]?.takeIf { it.isNotBlank() }?.let { alpn ->
            tlsSettings.put("alpn", JSONArray(alpn.split(',').map { it.trim() }))
        }
        return tlsSettings
    }

    internal fun requireTlsCertificateValidation(params: Map<String, String>) {
        require(
            (params["allowInsecure"] ?: params["insecure"])
                ?.let { it.equals("true", ignoreCase = true) || it == "1" } != true
        ) {
            "TLS certificate validation cannot be disabled"
        }
    }
}
