package Models

import android.content.Context
import android.util.Log
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.SNIHostName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException

/** Runs bounded Xray probes, caches successful results, and classifies connection failures. */
object XrayDiagnostics {
    const val MAX_CONCURRENT_TESTS = 128
    const val MAX_XRAY_WORKERS = 128
    internal val scanDispatcher = Dispatchers.IO.limitedParallelism(MAX_XRAY_WORKERS)
    private const val TAG = "VPN_DIAG"
    private const val TEST_HOST = "www.gstatic.com"
    private const val TEST_PATH = "/generate_204"
    private const val PROBE_TIMEOUT_MS = 3_500

    /** Results shown to the user; a negative Xray delay indicates a failed probe. */
    data class ConfigTestResult(
        val xrayDelayMs: Long,
        val tcpPingMs: Long,
        val error: String? = null,
        val fromCache: Boolean = false
    )

    private const val CACHE_NAME = "verified_vpn_configs"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    internal fun safeWorkerCount(candidateCount: Int): Int =
        candidateCount.coerceAtLeast(0).coerceAtMost(MAX_XRAY_WORKERS)

    internal suspend fun testConfigSafely(
        tcpPingMs: Long?,
        onMemoryPressure: () -> Unit,
        reportFailure: (String, Throwable?) -> Unit = { message, error ->
            if (error == null) Log.e(TAG, message) else Log.e(TAG, message, error)
        },
        probe: suspend () -> ConfigTestResult
    ): ConfigTestResult = try {
        probe().also { result ->
            if (result.error == "memory_pressure") onMemoryPressure()
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: OutOfMemoryError) {
        onMemoryPressure()
        reportFailure("Server probe stopped because the process is low on memory", null)
        ConfigTestResult(-1L, tcpPingMs ?: -1L, "memory_pressure")
    } catch (error: LinkageError) {
        reportFailure("Server probe failed because the native core is unavailable", error)
        ConfigTestResult(-1L, tcpPingMs ?: -1L, "native_core_unavailable")
    } catch (error: Exception) {
        reportFailure("Server probe failed safely cause=${error.javaClass.simpleName}", error)
        ConfigTestResult(-1L, tcpPingMs ?: -1L, errorCategory(error))
    }

    fun cachedSuccess(context: Context, link: String, nowMs: Long = System.currentTimeMillis()): ConfigTestResult? {
        val preferences = context.getSharedPreferences(CACHE_NAME, Context.MODE_PRIVATE)
        val key = cacheKey(link)
        val verifiedAt = preferences.getLong("$key.verifiedAt", 0L)
        if (verifiedAt <= 0L || nowMs - verifiedAt !in 0..CACHE_TTL_MS) {
            preferences.edit().remove("$key.verifiedAt").remove("$key.rtt").remove("$key.tcp").apply()
            return null
        }
        val rtt = preferences.getLong("$key.rtt", -1L)
        if (rtt < 0L) return null
        return ConfigTestResult(
            xrayDelayMs = rtt,
            tcpPingMs = preferences.getLong("$key.tcp", -1L),
            fromCache = true
        )
    }

    private fun cacheSuccess(context: Context, link: String, result: ConfigTestResult) {
        context.getSharedPreferences(CACHE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong("${cacheKey(link)}.verifiedAt", System.currentTimeMillis())
            .putLong("${cacheKey(link)}.rtt", result.xrayDelayMs)
            .putLong("${cacheKey(link)}.tcp", result.tcpPingMs)
            .apply()
    }

    private fun invalidateCache(context: Context, link: String) {
        val key = cacheKey(link)
        context.getSharedPreferences(CACHE_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("$key.verifiedAt")
            .remove("$key.rtt")
            .remove("$key.tcp")
            .apply()
    }

    private fun cacheKey(link: String): String {
        val identity = SubscriptionManager.configIdentity(link)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    /** Measures reachability through the generated SOCKS proxy and records the result. */
    fun testConfig(
        context: Context,
        link: String,
        source: String,
        measuredTcpPingMs: Long? = null
    ): ConfigTestResult {
        val protocol = link.substringBefore("://").lowercase()
        Log.i(TAG, "Config test started source=$source protocol=$protocol")

        val tcpPingMs = measuredTcpPingMs ?: measureTcpPing(link)
        var controller: CoreController? = null
        var stage = "xray_start"
        return try {
            XrayCoreEnvironment.initialize(context)
            val socksPort = ServerSocket(0).use { it.localPort }
            val config = XrayConfigBuilder.build(link, socksPort)
            controller = Libv2ray.newCoreController(diagnosticsCallback(protocol))
                ?: throw IllegalStateException("Could not create Xray controller")
            controller.startLoop(config)
            if (!controller.isRunning) {
                throw IllegalStateException("Xray core did not start")
            }
            stage = "socks_tls_probe"
            val startedAt = System.nanoTime()
            val responseCode = probeThroughSocks(socksPort)
            if (responseCode != 204) throw ProbeFailure("unexpected_http_response")
            val delay = (System.nanoTime() - startedAt) / 1_000_000L
            Log.i(TAG, "Config test passed source=$source protocol=$protocol xrayMs=$delay tcpPingMs=$tcpPingMs")
            ConfigTestResult(delay, tcpPingMs).also {
                cacheSuccess(context, link, it)
                recordProbe(context, link, true, delay)
            }
        } catch (e: Exception) {
            val category = when (e) {
                is ProbeFailure -> e.category
                is SSLHandshakeException -> "tls_handshake_failed"
                is SocketTimeoutException -> "network_timeout"
                else -> errorCategory(e)
            }
            val causeTypes = generateSequence(e as Throwable?) { it.cause }
                .map { it.javaClass.simpleName }
                .distinct()
                .take(4)
                .joinToString(">")
            Log.e(TAG, "Config test failed source=$source protocol=$protocol stage=$stage error=$category causes=$causeTypes tcpPingMs=$tcpPingMs")
            invalidateCache(context, link)
            ConfigTestResult(-1L, tcpPingMs, category).also {
                recordProbe(context, link, false, null)
            }
        } catch (error: LinkageError) {
            Log.e(TAG, "Xray native core is unavailable cause=${error.javaClass.simpleName}")
            invalidateCache(context, link)
            ConfigTestResult(-1L, tcpPingMs, "native_core_unavailable").also {
                recordProbe(context, link, false, null)
            }
        } catch (error: OutOfMemoryError) {
            Log.e(TAG, "Xray probe stopped because the process is low on memory")
            ConfigTestResult(-1L, tcpPingMs, "memory_pressure")
        } finally {
            try {
                controller?.stopLoop()
            } catch (e: Exception) {
                Log.w(TAG, "Diagnostic Xray shutdown failed cause=${e.javaClass.simpleName}")
            } catch (error: LinkageError) {
                Log.e(TAG, "Diagnostic Xray native shutdown failed", error)
            } catch (error: OutOfMemoryError) {
                Log.e(TAG, "Xray native shutdown skipped because the process is low on memory")
            }
        }
    }

    private fun recordProbe(
        context: Context,
        link: String,
        success: Boolean,
        latencyMs: Long?
    ) {
        try {
            ProbeReportRepository.record(
                context,
                link,
                ProbeReportRepository.networkType(context),
                success,
                latencyMs
            )
        } catch (error: Exception) {
            Log.w(TAG, "Local probe history could not be saved cause=${error.javaClass.simpleName}")
        }
    }

    private fun diagnosticsCallback(protocol: String) = object : CoreCallbackHandler {
        override fun onEmitStatus(code: Long, message: String?): Long {
            Log.d(TAG, "Diagnostic Xray status protocol=$protocol code=$code")
            return 0
        }

        override fun shutdown(): Long = 0

        override fun startup(): Long {
            Log.d(TAG, "Diagnostic Xray started protocol=$protocol")
            return 0
        }
    }

    private fun probeThroughSocks(socksPort: Int): Int {
        Socket().use { socket ->
            socket.soTimeout = PROBE_TIMEOUT_MS
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), 2_000)
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            val greeting = ByteArray(2)
            input.readFully(greeting)
            if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) {
                throw ProbeFailure("socks_authentication_rejected")
            }

            val hostBytes = TEST_HOST.toByteArray(Charsets.US_ASCII)
            output.write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
            output.write(hostBytes)
            output.write(byteArrayOf(1, -69)) // Destination port 443.
            output.flush()

            val reply = ByteArray(4)
            input.readFully(reply)
            if (reply[0].toInt() != 5) throw ProbeFailure("invalid_socks_reply")
            if (reply[1].toInt() != 0) throw ProbeFailure("socks_connect_rejected")
            when (reply[3].toInt() and 0xff) {
                1 -> input.readFully(ByteArray(4))
                3 -> input.readFully(ByteArray(input.readUnsignedByte()))
                4 -> input.readFully(ByteArray(16))
                else -> throw ProbeFailure("invalid_socks_address")
            }
            input.readFully(ByteArray(2))

            val sslSocket = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, TEST_HOST, 443, true) as SSLSocket
            sslSocket.use { tls ->
                tls.soTimeout = PROBE_TIMEOUT_MS
                val parameters: SSLParameters = tls.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                parameters.serverNames = listOf(SNIHostName(TEST_HOST))
                tls.sslParameters = parameters
                tls.startHandshake()

                tls.outputStream.write(
                    "GET $TEST_PATH HTTP/1.1\r\nHost: $TEST_HOST\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII)
                )
                tls.outputStream.flush()
                val status = readHttpStatusLine(tls.inputStream.buffered())
                return status.split(' ').getOrNull(1)?.toIntOrNull()
                    ?: throw ProbeFailure("invalid_http_status")
            }
        }
    }

    private fun readHttpStatusLine(input: java.io.BufferedInputStream): String {
        val line = StringBuilder()
        while (line.length < 4096) {
            val next = input.read()
            if (next < 0) break
            if (next == '\n'.code) return line.toString().trimEnd('\r')
            line.append(next.toChar())
        }
        throw ProbeFailure("invalid_http_status")
    }

    private class ProbeFailure(val category: String) : IOException(category)

    /** Measures a bounded TCP connection time; it is not the Xray tunnel RTT. */
    fun measureTcpPing(link: String, timeoutMs: Int = 600): Long {
        val endpoint = XrayConfigBuilder.endpoint(link) ?: return -1L
        return try {
            val start = System.nanoTime()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(endpoint.host, endpoint.port), timeoutMs)
            }
            (System.nanoTime() - start) / 1_000_000L
        } catch (_: Exception) {
            -1L
        }
    }

    fun errorCategory(error: Throwable): String {
        val message = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return when {
            error.javaClass.simpleName.equals("proxyerror", ignoreCase = true) ->
                "server_or_transport"
            listOf("config", "parse", "unknown field", "invalid").any(message::contains) ->
                "invalid_config"
            listOf("reality", "tls", "certificate", "handshake").any(message::contains) ->
                "security_handshake"
            listOf("dial", "timeout", "refused", "unreachable", "network").any(message::contains) ->
                "server_unreachable"
            else -> "core_error"
        }
    }
}
