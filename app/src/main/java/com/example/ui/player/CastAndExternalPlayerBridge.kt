package com.example.ui.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cast settings + External Player handoff + Ephemeral LAN HTTP .m3u8 Cast Bridge.
 */
object CastAndExternalPlayerBridge {

    private const val TAG = "CastExternalBridge"

    /**
     * Builds a validated [Intent.ACTION_VIEW] intent for VLC, MX Player, MPV, etc.
     * Includes `"title"` and exact millisecond `"position"` extras (both Int and Long keys
     * recognized across Android video players).
     *
     * Rejects unsafe schemes (`javascript:`, `file:` traversal, `data:`, `intent:`).
     */
    fun buildExternalPlayerIntent(
        streamUrl: String,
        title: String,
        positionMs: Long,
    ): Intent? {
        val trimmed = streamUrl.trim()
        val isSafe = UrlSecurity.isSafeHttpsUrl(trimmed) || isSafeLocalLanHttpUrl(trimmed)
        if (!isSafe) return null

        val safePosMs = positionMs.coerceAtLeast(0L)
        val safeTitle = title.trim().take(160).ifBlank { "OmniStream Video" }
        val uri = Uri.parse(trimmed)

        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/*")
            putExtra("title", safeTitle)
            // MX Player / VLC / MPV position extras (milliseconds)
            putExtra("position", safePosMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            putExtra("position_ms", safePosMs)
            putExtra("return_result", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun launchExternalPlayer(
        context: Context,
        streamUrl: String,
        title: String,
        positionMs: Long,
        chooserTitle: String,
    ): Boolean {
        val baseIntent = buildExternalPlayerIntent(streamUrl, title, positionMs) ?: return false
        return runCatching {
            val chooser = Intent.createChooser(baseIntent, chooserTitle).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.onFailure {
            AppLogger.w(TAG, "Failed launching external player", it)
        }.getOrDefault(false)
    }

    fun buildCastSettingsIntent(): Intent = Intent(Settings.ACTION_CAST_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun openCastSettings(context: Context): Boolean {
        return runCatching {
            context.startActivity(buildCastSettingsIntent())
            true
        }.onFailure {
            AppLogger.w(TAG, "Cast settings unavailable on device", it)
        }.getOrDefault(false)
    }

    internal fun isSafeLocalLanHttpUrl(raw: String): Boolean {
        if (!raw.startsWith("http://", ignoreCase = true)) return false
        if (raw.any { it == '\r' || it == '\n' || it.isISOControl() }) return false
        val host = runCatching { java.net.URI(raw).host?.lowercase(Locale.US) }.getOrNull() ?: return false
        return host == "127.0.0.1" ||
            host.startsWith("192.168.") ||
            host.startsWith("10.") ||
            isRfc1918ClassB(host)
    }

    private fun isRfc1918ClassB(host: String): Boolean {
        if (!host.startsWith("172.")) return false
        val secondOctet = host.split('.').getOrNull(1)?.toIntOrNull() ?: return false
        return secondOctet in 16..31
    }

    fun detectLocalLanIpv4(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            interfaces
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { addr ->
                    val ip = addr.hostAddress.orEmpty()
                    !addr.isLoopbackAddress && (ip.startsWith("192.168.") || ip.startsWith("10.") || isRfc1918ClassB(ip))
                }
                ?.hostAddress
                ?: "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}

/**
 * Ephemeral local LAN HTTP `.m3u8` bridge for smart TVs, DLNA/Cast receivers, and browsers.
 *
 * Security hardening:
 * - Binds strictly to an ephemeral OS port (`0`) only while active.
 * - Uses a cryptographically random 128-bit session token in the URL path (`/{token}/stream.m3u8`).
 * - Serves ONLY the currently registered HTTPS-validated stream URL; rejects all other paths with 404.
 * - Cleanly closes sockets and stops executor on [stop].
 */
class LanCastHttpBridge {

    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val running = AtomicBoolean(false)

    @Volatile
    private var sessionToken: String = ""

    @Volatile
    private var targetStreamUrl: String? = null

    @Volatile
    private var targetTitle: String = "OmniStream"

    val isRunning: Boolean
        get() = running.get()

    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun start(streamUrl: String, title: String, bindHost: String? = null): String? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(streamUrl) ?: return null
        val safeTitle = title.replace("\r", "").replace("\n", "").take(120).ifBlank { "OmniStream" }

        if (running.get() && serverSocket != null && sessionToken.isNotBlank()) {
            targetStreamUrl = safeUrl
            targetTitle = safeTitle
            val ip = bindHost ?: CastAndExternalPlayerBridge.detectLocalLanIpv4()
            return "http://$ip:${serverSocket!!.localPort}/$sessionToken/stream.m3u8"
        }

        stop()
        return try {
            val tokenBytes = ByteArray(16)
            SecureRandom().nextBytes(tokenBytes)
            sessionToken = tokenBytes.joinToString("") { "%02x".format(it) }
            targetStreamUrl = safeUrl
            targetTitle = safeTitle

            val socket = ServerSocket(0).apply {
                reuseAddress = true
            }
            serverSocket = socket
            running.set(true)
            val pool = Executors.newCachedThreadPool()
            executor = pool

            pool.execute { acceptLoop(socket) }
            val ip = bindHost ?: CastAndExternalPlayerBridge.detectLocalLanIpv4()
            "http://$ip:${socket.localPort}/$sessionToken/stream.m3u8"
        } catch (e: Exception) {
            AppLogger.w("LanCastHttpBridge", "Failed starting ephemeral LAN cast bridge", e)
            stop()
            null
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            executor?.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 4_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine()?.trim().orEmpty()
                // Drain remaining HTTP request headers cleanly
                var headerCount = 0
                while (headerCount < 64) {
                    val headerLine = reader.readLine() ?: break
                    if (headerLine.isEmpty()) break
                    headerCount++
                }
                val parts = requestLine.split(' ')
                val method = parts.getOrNull(0).orEmpty().uppercase(Locale.US)
                val path = parts.getOrNull(1)?.substringBefore('?').orEmpty()

                val expectedPath = "/$sessionToken/stream.m3u8"
                val streamUrl = targetStreamUrl
                val out = sock.getOutputStream()

                if ((method != "GET" && method != "HEAD") || path != expectedPath || streamUrl == null) {
                    val notFound = "HTTP/1.1 404 Not Found\r\n" +
                        "Content-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Length: 9\r\n" +
                        "Connection: close\r\n\r\n" +
                        "Not Found"
                    out.write(notFound.toByteArray(Charsets.UTF_8))
                    out.flush()
                    return
                }

                val playlist = buildHlsBridgePlaylist(streamUrl, targetTitle)
                val bodyBytes = playlist.toByteArray(Charsets.UTF_8)
                val headers = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(headers.toByteArray(Charsets.UTF_8))
                if (method == "GET") {
                    out.write(bodyBytes)
                }
                out.flush()
            }
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor?.shutdownNow() }
        executor = null
        sessionToken = ""
        targetStreamUrl = null
    }

    companion object {
        internal fun buildHlsBridgePlaylist(streamUrl: String, title: String): String {
            val lower = streamUrl.lowercase(Locale.US)
            return if (lower.contains(".m3u8")) {
                "#EXTM3U\n" +
                    "#EXT-X-VERSION:3\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=4500000,NAME=\"$title\"\n" +
                    "$streamUrl\n"
            } else {
                "#EXTM3U\n" +
                    "#EXT-X-VERSION:3\n" +
                    "#EXT-X-TARGETDURATION:7200\n" +
                    "#EXTINF:7200.0,$title\n" +
                    "$streamUrl\n" +
                    "#EXT-X-ENDLIST\n"
            }
        }
    }
}
