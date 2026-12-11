package com.example.ui.player

import android.net.Uri
import com.example.core.AppLogger
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Strict deep-link allow-list validator for `omnistream://party/{code}`.
 * Enforces exact scheme (`omnistream`), exact host (`party`), single path segment,
 * and strict 6-character uppercase alphanumeric room code (`^[A-Z0-9]{6}$`).
 */
object WatchPartyDeepLinkParser {
    val ROOM_CODE_REGEX = Regex("^[A-Z0-9]{6}$")

    fun parseRoomCode(uri: Uri?): String? {
        if (uri == null) return null
        return parseRoomCodeString(uri.toString())
    }

    fun parseRoomCodeString(rawUri: String?): String? {
        if (rawUri.isNullOrBlank()) return null
        val trimmed = rawUri.trim()
        if (trimmed.any { it == '\r' || it == '\n' || it.isISOControl() }) return null
        return try {
            val parsed = URI(trimmed)
            if (!parsed.scheme.equals("omnistream", ignoreCase = false)) return null
            if (!parsed.host.equals("party", ignoreCase = false)) return null
            if (!parsed.userInfo.isNullOrEmpty()) return null
            if (parsed.rawPath.orEmpty().contains("..")) return null
            val segments = parsed.path.orEmpty()
                .trim('/')
                .split('/')
                .filter { it.isNotEmpty() }
            if (segments.size != 1) return null
            val candidate = segments[0]
            candidate.takeIf { ROOM_CODE_REGEX.matches(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun normalizeAndValidateRoomCode(raw: String?): String? {
        val candidate = raw?.trim()?.uppercase(Locale.US).orEmpty()
        return candidate.takeIf { ROOM_CODE_REGEX.matches(it) }
    }

    fun buildDeepLink(roomCode: String): String? {
        val valid = normalizeAndValidateRoomCode(roomCode) ?: return null
        return "omnistream://party/$valid"
    }
}

data class WatchPartyChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: String,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class WatchPartyEmojiBurst(
    val id: String = UUID.randomUUID().toString(),
    val emoji: String,
    val sender: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class WatchPartySyncSnapshot(
    val roomCode: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val playbackSpeed: Float,
    val updatedAtMs: Long,
    val participantsCount: Int = 1,
    val messages: List<WatchPartyChatMessage> = emptyList(),
    val emojiBursts: List<WatchPartyEmojiBurst> = emptyList(),
)

data class WatchPartyState(
    val isActive: Boolean = false,
    val isHost: Boolean = false,
    val roomCode: String = "",
    val shareLink: String = "",
    val hostLanEndpoint: String = "",
    val participantsCount: Int = 1,
    val messages: List<WatchPartyChatMessage> = emptyList(),
    val emojiBursts: List<WatchPartyEmojiBurst> = emptyList(),
    val lastSyncDriftMs: Long = 0L,
    val statusMessage: String? = null,
)

data class WatchPartySyncAdjustment(
    val shouldPlay: Boolean,
    val targetPositionMs: Long?,
    val driftMs: Long,
)

/**
 * Self-contained Watch Party engine providing:
 * - Cryptographically random 6-character room codes (`^[A-Z0-9]{6}$`)
 * - `omnistream://party/{code}` deep-link generation and validation
 * - Millisecond play/pause/seek synchronization over LAN HTTP (Host server + Guest sync client)
 * - Real-time sanitized chat messages and floating emoji bursts
 */
class WatchPartyEngine(
    private val httpClient: OkHttpClient = OkHttpClient(),
    moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build(),
) {
    private val snapshotAdapter = moshi.adapter(WatchPartySyncSnapshot::class.java)
    private val chatAdapter = moshi.adapter(WatchPartyChatMessage::class.java)
    private val emojiAdapter = moshi.adapter(WatchPartyEmojiBurst::class.java)

    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val hostRunning = AtomicBoolean(false)

    @Volatile
    private var activeRoomCode: String = ""

    @Volatile
    private var isHostRole: Boolean = false

    @Volatile
    private var hostBaseUrl: String? = null

    @Volatile
    private var hostIsPlaying: Boolean = false

    @Volatile
    private var hostPositionMs: Long = 0L

    @Volatile
    private var hostSpeed: Float = 1.0f

    @Volatile
    private var hostUpdatedAtMs: Long = System.currentTimeMillis()

    @Volatile
    private var participantsCount: Int = 1

    private val chatMessages = CopyOnWriteArrayList<WatchPartyChatMessage>()
    private val emojiBursts = CopyOnWriteArrayList<WatchPartyEmojiBurst>()

    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun hostRoom(
        initialPositionMs: Long = 0L,
        isPlaying: Boolean = false,
        playbackSpeed: Float = 1.0f,
        bindHost: String? = null,
    ): WatchPartyState {
        leaveRoom()
        val code = generateRoomCode()
        activeRoomCode = code
        isHostRole = true
        hostPositionMs = initialPositionMs.coerceAtLeast(0L)
        hostIsPlaying = isPlaying
        hostSpeed = playbackSpeed
        hostUpdatedAtMs = System.currentTimeMillis()
        participantsCount = 1

        var endpoint = ""
        try {
            val socket = ServerSocket(0).apply { reuseAddress = true }
            serverSocket = socket
            hostRunning.set(true)
            val pool = Executors.newCachedThreadPool()
            executor = pool
            pool.execute { acceptLoop(socket) }
            val lanIp = bindHost ?: CastAndExternalPlayerBridge.detectLocalLanIpv4()
            endpoint = "http://$lanIp:${socket.localPort}"
            hostBaseUrl = endpoint
        } catch (e: Exception) {
            AppLogger.w(TAG, "WatchParty host socket failed; staying active in local room mode", e)
        }

        return currentStateSnapshot(
            statusMessage = "Room $code live",
        ).copy(hostLanEndpoint = endpoint)
    }

    @Synchronized
    fun joinRoom(
        rawCode: String,
        rawHostEndpoint: String? = null,
    ): WatchPartyState? {
        val validCode = WatchPartyDeepLinkParser.normalizeAndValidateRoomCode(rawCode) ?: return null
        leaveRoom()
        activeRoomCode = validCode
        isHostRole = false
        participantsCount = 2
        val safeEndpoint = sanitizePartyEndpointOrNull(rawHostEndpoint)
        hostBaseUrl = safeEndpoint
        return currentStateSnapshot(
            statusMessage = if (safeEndpoint != null) "Connected to room $validCode" else "Joined room $validCode",
        )
    }

    fun updateHostPlayback(
        isPlaying: Boolean,
        positionMs: Long,
        playbackSpeed: Float = 1.0f,
    ) {
        if (!isHostRole || activeRoomCode.isBlank()) return
        hostIsPlaying = isPlaying
        hostPositionMs = positionMs.coerceAtLeast(0L)
        hostSpeed = playbackSpeed
        hostUpdatedAtMs = System.currentTimeMillis()
    }

    suspend fun pollGuestSync(
        localPositionMs: Long,
        localIsPlaying: Boolean,
    ): Pair<WatchPartyState, WatchPartySyncAdjustment?> = withContext(Dispatchers.IO) {
        val endpoint = hostBaseUrl
        val code = activeRoomCode
        if (isHostRole || code.isBlank() || endpoint.isNullOrBlank()) {
            return@withContext currentStateSnapshot() to null
        }

        val url = "$endpoint/party/$code/state"
        val req = Request.Builder().url(url).get().build()
        val remote = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                snapshotAdapter.fromJson(body)
            }
        }.getOrNull() ?: return@withContext currentStateSnapshot() to null

        participantsCount = remote.participantsCount.coerceAtLeast(2)
        mergeMessages(remote.messages)
        mergeEmojiBursts(remote.emojiBursts)

        val adjustment = computeSyncAdjustment(
            remote = remote,
            localPositionMs = localPositionMs,
            localIsPlaying = localIsPlaying,
            nowMs = System.currentTimeMillis(),
        )
        currentStateSnapshot(lastSyncDriftMs = adjustment.driftMs) to adjustment
    }

    suspend fun sendChatMessage(
        sender: String,
        rawText: String,
    ): WatchPartyState = withContext(Dispatchers.IO) {
        val sanitized = sanitizeChatText(rawText) ?: return@withContext currentStateSnapshot()
        val msg = WatchPartyChatMessage(
            sender = sender.trim().take(24).ifBlank { if (isHostRole) "Host" else "Guest" },
            text = sanitized,
        )
        appendMessage(msg)

        val endpoint = hostBaseUrl
        val code = activeRoomCode
        if (!isHostRole && !endpoint.isNullOrBlank() && code.isNotBlank()) {
            runCatching {
                val json = chatAdapter.toJson(msg)
                val req = Request.Builder()
                    .url("$endpoint/party/$code/chat")
                    .post(json.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                httpClient.newCall(req).execute().close()
            }
        }
        currentStateSnapshot()
    }

    suspend fun sendEmojiBurst(
        sender: String,
        rawEmoji: String,
    ): WatchPartyState = withContext(Dispatchers.IO) {
        val emoji = rawEmoji.trim().take(8)
        if (emoji !in ALLOWED_EMOJIS) return@withContext currentStateSnapshot()
        val burst = WatchPartyEmojiBurst(
            emoji = emoji,
            sender = sender.trim().take(24).ifBlank { if (isHostRole) "Host" else "Guest" },
        )
        appendEmojiBurst(burst)

        val endpoint = hostBaseUrl
        val code = activeRoomCode
        if (!isHostRole && !endpoint.isNullOrBlank() && code.isNotBlank()) {
            runCatching {
                val json = emojiAdapter.toJson(burst)
                val req = Request.Builder()
                    .url("$endpoint/party/$code/emoji")
                    .post(json.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                httpClient.newCall(req).execute().close()
            }
        }
        currentStateSnapshot()
    }

    fun pruneExpiredEmojiBursts(nowMs: Long = System.currentTimeMillis()): WatchPartyState {
        emojiBursts.removeAll { nowMs - it.createdAtMs > EMOJI_TTL_MS }
        return currentStateSnapshot()
    }

    @Synchronized
    fun leaveRoom(): WatchPartyState {
        hostRunning.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor?.shutdownNow() }
        executor = null
        activeRoomCode = ""
        isHostRole = false
        hostBaseUrl = null
        participantsCount = 1
        chatMessages.clear()
        emojiBursts.clear()
        return WatchPartyState()
    }

    fun currentStateSnapshot(
        lastSyncDriftMs: Long = 0L,
        statusMessage: String? = null,
    ): WatchPartyState {
        val code = activeRoomCode
        if (code.isBlank()) return WatchPartyState()
        return WatchPartyState(
            isActive = true,
            isHost = isHostRole,
            roomCode = code,
            shareLink = WatchPartyDeepLinkParser.buildDeepLink(code).orEmpty(),
            hostLanEndpoint = hostBaseUrl.orEmpty(),
            participantsCount = participantsCount,
            messages = chatMessages.toList(),
            emojiBursts = emojiBursts.toList(),
            lastSyncDriftMs = lastSyncDriftMs,
            statusMessage = statusMessage,
        )
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (hostRunning.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            executor?.execute { handleHttpRequest(client) }
        }
    }

    private fun handleHttpRequest(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 4_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine()?.trim().orEmpty()
                val parts = requestLine.split(' ')
                val method = parts.getOrNull(0).orEmpty().uppercase(Locale.US)
                val path = parts.getOrNull(1)?.substringBefore('?').orEmpty()

                var contentLength = 0
                while (true) {
                    val headerLine = reader.readLine() ?: break
                    if (headerLine.isEmpty()) break
                    if (headerLine.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = headerLine.substringAfter(':').trim().toIntOrNull()
                            ?.coerceIn(0, MAX_REQUEST_BODY_BYTES) ?: 0
                    }
                }
                val body = if (contentLength > 0) {
                    val buf = CharArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val n = reader.read(buf, readTotal, contentLength - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    String(buf, 0, readTotal)
                } else {
                    ""
                }

                val code = activeRoomCode
                val out = sock.getOutputStream()
                when {
                    method == "GET" && path == "/party/$code/state" -> {
                        participantsCount = maxOf(participantsCount, 2)
                        val snap = WatchPartySyncSnapshot(
                            roomCode = code,
                            isPlaying = hostIsPlaying,
                            positionMs = hostPositionMs,
                            playbackSpeed = hostSpeed,
                            updatedAtMs = hostUpdatedAtMs,
                            participantsCount = participantsCount,
                            messages = chatMessages.takeLast(MAX_CHAT_HISTORY),
                            emojiBursts = emojiBursts.takeLast(12),
                        )
                        writeJsonResponse(out, 200, "OK", snapshotAdapter.toJson(snap))
                    }
                    method == "POST" && path == "/party/$code/chat" -> {
                        val incoming = runCatching { chatAdapter.fromJson(body) }.getOrNull()
                        val safeText = sanitizeChatText(incoming?.text)
                        if (incoming != null && safeText != null) {
                            appendMessage(
                                incoming.copy(
                                    sender = incoming.sender.trim().take(24).ifBlank { "Guest" },
                                    text = safeText,
                                ),
                            )
                            writeJsonResponse(out, 200, "OK", "{\"ok\":true}")
                        } else {
                            writeJsonResponse(out, 400, "Bad Request", "{\"error\":\"invalid_chat\"}")
                        }
                    }
                    method == "POST" && path == "/party/$code/emoji" -> {
                        val incoming = runCatching { emojiAdapter.fromJson(body) }.getOrNull()
                        if (incoming != null && incoming.emoji in ALLOWED_EMOJIS) {
                            appendEmojiBurst(
                                incoming.copy(
                                    sender = incoming.sender.trim().take(24).ifBlank { "Guest" },
                                ),
                            )
                            writeJsonResponse(out, 200, "OK", "{\"ok\":true}")
                        } else {
                            writeJsonResponse(out, 400, "Bad Request", "{\"error\":\"invalid_emoji\"}")
                        }
                    }
                    else -> writeJsonResponse(out, 404, "Not Found", "{\"error\":\"not_found\"}")
                }
            }
        }
    }

    private fun writeJsonResponse(
        out: java.io.OutputStream,
        code: Int,
        reason: String,
        json: String,
    ) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun appendMessage(msg: WatchPartyChatMessage) {
        if (chatMessages.any { it.id == msg.id }) return
        chatMessages.add(msg)
        while (chatMessages.size > MAX_CHAT_HISTORY) {
            chatMessages.removeAt(0)
        }
    }

    private fun mergeMessages(remote: List<WatchPartyChatMessage>) {
        remote.forEach { appendMessage(it) }
    }

    private fun appendEmojiBurst(burst: WatchPartyEmojiBurst) {
        if (emojiBursts.any { it.id == burst.id }) return
        emojiBursts.add(burst)
        while (emojiBursts.size > 16) {
            emojiBursts.removeAt(0)
        }
    }

    private fun mergeEmojiBursts(remote: List<WatchPartyEmojiBurst>) {
        remote.forEach { appendEmojiBurst(it) }
    }

    companion object {
        private const val TAG = "WatchPartyEngine"
        private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val MAX_CHAT_HISTORY = 60
        private const val MAX_CHAT_CHARS = 240
        private const val MAX_REQUEST_BODY_BYTES = 4096
        const val SYNC_DRIFT_THRESHOLD_MS = 600L
        const val EMOJI_TTL_MS = 3_500L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val ALLOWED_EMOJIS: List<String> = listOf("🔥", "😂", "😮", "❤️", "👏", "🍿")

        fun generateRoomCode(): String {
            val rng = SecureRandom()
            return buildString(6) {
                repeat(6) {
                    append(CODE_ALPHABET[rng.nextInt(CODE_ALPHABET.length)])
                }
            }
        }

        fun sanitizeChatText(raw: String?): String? {
            val cleaned = raw.orEmpty()
                .replace(Regex("[\\p{Cntrl}&&[^\t]]"), " ")
                .trim()
                .take(MAX_CHAT_CHARS)
            return cleaned.takeIf { it.isNotEmpty() }
        }

        fun computeSyncAdjustment(
            remote: WatchPartySyncSnapshot,
            localPositionMs: Long,
            localIsPlaying: Boolean,
            nowMs: Long = System.currentTimeMillis(),
        ): WatchPartySyncAdjustment {
            val elapsedMs = if (remote.isPlaying) {
                ((nowMs - remote.updatedAtMs).coerceIn(0L, 10_000L) * remote.playbackSpeed).toLong()
            } else {
                0L
            }
            val expectedRemotePos = (remote.positionMs + elapsedMs).coerceAtLeast(0L)
            val drift = expectedRemotePos - localPositionMs
            val targetPos = if (abs(drift) > SYNC_DRIFT_THRESHOLD_MS) expectedRemotePos else null
            return WatchPartySyncAdjustment(
                shouldPlay = remote.isPlaying,
                targetPositionMs = targetPos,
                driftMs = drift,
            )
        }

        internal fun sanitizePartyEndpointOrNull(raw: String?): String? {
            val trimmed = raw?.trim()?.trimEnd('/').orEmpty()
            if (trimmed.isEmpty()) return null
            if (com.example.core.UrlSecurity.isSafeHttpsUrl(trimmed)) return trimmed
            if (CastAndExternalPlayerBridge.isSafeLocalLanHttpUrl(trimmed)) return trimmed
            return null
        }
    }
}
