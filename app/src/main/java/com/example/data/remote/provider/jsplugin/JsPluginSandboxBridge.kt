package com.example.data.remote.provider.jsplugin

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.provider.awaitCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Per-execution Jsoup DOM registry backing the `cheerio` / `cheerio-without-node-native`
 * sandbox shim inside QuickJS. Disposes all parsed Documents once the plugin invocation finishes.
 */
internal class JsoupDomRegistry {
    private val nextDocId = AtomicInteger(1)
    private val docs = HashMap<Int, Document>()
    private val nodeTables = HashMap<Int, HashMap<Int, Element>>()
    private val nodeReverseTables = HashMap<Int, java.util.IdentityHashMap<Element, Int>>()
    private val nextNodeId = AtomicInteger(1)

    fun load(html: String): Int {
        val docId = nextDocId.getAndIncrement()
        val doc = Jsoup.parse(html)
        docs[docId] = doc
        nodeTables[docId] = HashMap()
        nodeReverseTables[docId] = java.util.IdentityHashMap()
        registerNode(docId, doc)
        return docId
    }

    private fun registerNode(docId: Int, element: Element): Int {
        val rev = nodeReverseTables[docId] ?: return -1
        rev[element]?.let { return it }
        val id = nextNodeId.getAndIncrement()
        nodeTables[docId]?.put(id, element)
        rev[element] = id
        return id
    }

    private fun getElement(docId: Int, nodeId: Int): Element? {
        if (nodeId <= 0) return docs[docId]
        return nodeTables[docId]?.get(nodeId) ?: docs[docId]
    }

    private fun normalizeSelector(raw: String): String {
        var sel = raw.trim()
        if (sel.isEmpty()) return ""
        if (sel.startsWith(":scope", ignoreCase = true)) {
            sel = sel.substring(6).trimStart().removePrefix(">").trimStart()
        }
        sel = sel.replace(JQUERY_FIRST_REGEX, ":eq(0)")
        sel = sel.replace(CONTAINS_QUOTED_REGEX) { match ->
            ":${match.groupValues[1]}(${match.groupValues[3]})"
        }
        return sel
    }

    private fun selectElementsSafe(base: Element, selector: String): List<Element> {
        val clean = normalizeSelector(selector)
        if (clean.isEmpty()) return emptyList()
        val direct = runCatching { base.select(clean) }.getOrNull()
        if (direct != null) return direct
        val branches = splitTopLevelSelectorCommas(clean)
        if (branches.size <= 1) return emptyList()
        val seen = java.util.IdentityHashMap<Element, Boolean>()
        val out = ArrayList<Element>()
        branches.forEach { branch ->
            runCatching { base.select(branch) }.getOrNull()?.forEach { el ->
                if (seen.put(el, true) == null) {
                    out.add(el)
                }
            }
        }
        return out
    }

    private fun splitTopLevelSelectorCommas(selector: String): List<String> {
        val parts = ArrayList<String>()
        val sb = StringBuilder()
        var parenDepth = 0
        var bracketDepth = 0
        var quoteChar = '\u0000'
        for (i in selector.indices) {
            val c = selector[i]
            if (quoteChar != '\u0000') {
                sb.append(c)
                if (c == quoteChar && selector.getOrNull(i - 1) != '\\') {
                    quoteChar = '\u0000'
                }
                continue
            }
            when (c) {
                '\'', '"' -> {
                    quoteChar = c
                    sb.append(c)
                }
                '(' -> {
                    parenDepth++
                    sb.append(c)
                }
                ')' -> {
                    if (parenDepth > 0) parenDepth--
                    sb.append(c)
                }
                '[' -> {
                    bracketDepth++
                    sb.append(c)
                }
                ']' -> {
                    if (bracketDepth > 0) bracketDepth--
                    sb.append(c)
                }
                ',' if parenDepth == 0 && bracketDepth == 0 -> {
                    val item = sb.toString().trim()
                    if (item.isNotEmpty()) parts.add(item)
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) parts.add(tail)
        return parts
    }

    fun select(docId: Int, contextNodeId: Int, selector: String): String {
        val base = getElement(docId, contextNodeId) ?: return "[]"
        val arr = JSONArray()
        selectElementsSafe(base, selector).forEach { el ->
            arr.put(registerNode(docId, el))
        }
        return arr.toString()
    }

    fun attr(docId: Int, nodeId: Int, name: String): String {
        val el = getElement(docId, nodeId) ?: return NULL_SENTINEL
        return if (el.hasAttr(name)) el.attr(name) else NULL_SENTINEL
    }

    fun setAttr(docId: Int, nodeId: Int, name: String, value: String?) {
        val el = getElement(docId, nodeId) ?: return
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        if (value == null) {
            el.removeAttr(cleanName)
        } else {
            el.attr(cleanName, value)
        }
    }

    fun attribsJson(docId: Int, nodeId: Int): String {
        val el = getElement(docId, nodeId) ?: return "{}"
        val obj = JSONObject()
        el.attributes().forEach { a -> obj.put(a.key, a.value) }
        return obj.toString()
    }

    fun text(docId: Int, nodeId: Int): String =
        getElement(docId, nodeId)?.text().orEmpty()

    fun html(docId: Int, nodeId: Int): String =
        getElement(docId, nodeId)?.html().orEmpty()

    fun outerHtml(docId: Int, nodeId: Int): String =
        getElement(docId, nodeId)?.outerHtml().orEmpty()

    fun children(docId: Int, nodeId: Int, selector: String?): String {
        val el = getElement(docId, nodeId) ?: return "[]"
        val kids = el.children()
        val arr = JSONArray()
        val sel = normalizeSelector(selector.orEmpty())
        kids.forEach { child ->
            if (sel.isEmpty() || matchesElementSafe(child, sel)) {
                arr.put(registerNode(docId, child))
            }
        }
        return arr.toString()
    }

    fun parent(docId: Int, nodeId: Int): Int {
        val parent = getElement(docId, nodeId)?.parent() ?: return -1
        return registerNode(docId, parent)
    }

    fun closest(docId: Int, nodeId: Int, selector: String): Int {
        val el = getElement(docId, nodeId) ?: return -1
        val norm = normalizeSelector(selector)
        if (norm.isEmpty()) return -1
        val found = runCatching { el.closest(norm) }.getOrNull() ?: return -1
        return registerNode(docId, found)
    }

    fun filter(docId: Int, nodeIdsJson: String, selector: String): String {
        val sel = normalizeSelector(selector)
        if (sel.isEmpty()) return nodeIdsJson
        val input = runCatching { JSONArray(nodeIdsJson) }.getOrNull() ?: return "[]"
        val out = JSONArray()
        for (i in 0 until input.length()) {
            val id = input.optInt(i, -1)
            val el = getElement(docId, id) ?: continue
            if (matchesElementSafe(el, sel)) {
                out.put(id)
            }
        }
        return out.toString()
    }

    fun matchesSelector(docId: Int, nodeId: Int, selector: String): Boolean {
        val el = getElement(docId, nodeId) ?: return false
        val sel = normalizeSelector(selector)
        if (sel.isEmpty()) return false
        return matchesElementSafe(el, sel)
    }

    private fun matchesElementSafe(el: Element, selector: String): Boolean {
        val direct = runCatching { el.`is`(selector) }.getOrNull()
        if (direct != null) return direct
        val branches = splitTopLevelSelectorCommas(selector)
        return branches.any { branch -> runCatching { el.`is`(branch) }.getOrDefault(false) }
    }

    fun hasClass(docId: Int, nodeId: Int, className: String): Boolean =
        getElement(docId, nodeId)?.hasClass(className.trim()) == true

    fun next(docId: Int, nodeId: Int): Int {
        val sibling = getElement(docId, nodeId)?.nextElementSibling() ?: return -1
        return registerNode(docId, sibling)
    }

    fun prev(docId: Int, nodeId: Int): Int {
        val sibling = getElement(docId, nodeId)?.previousElementSibling() ?: return -1
        return registerNode(docId, sibling)
    }

    fun siblings(docId: Int, nodeId: Int, selector: String?): String {
        val el = getElement(docId, nodeId) ?: return "[]"
        val sel = normalizeSelector(selector.orEmpty())
        val arr = JSONArray()
        el.siblingElements().forEach { sib ->
            if (sel.isEmpty() || matchesElementSafe(sib, sel)) {
                arr.put(registerNode(docId, sib))
            }
        }
        return arr.toString()
    }

    fun nextAll(docId: Int, nodeId: Int, selector: String?): String {
        val el = getElement(docId, nodeId) ?: return "[]"
        val sel = normalizeSelector(selector.orEmpty())
        val arr = JSONArray()
        var cur = el.nextElementSibling()
        while (cur != null) {
            if (sel.isEmpty() || matchesElementSafe(cur, sel)) {
                arr.put(registerNode(docId, cur))
            }
            cur = cur.nextElementSibling()
        }
        return arr.toString()
    }

    fun prevAll(docId: Int, nodeId: Int, selector: String?): String {
        val el = getElement(docId, nodeId) ?: return "[]"
        val sel = normalizeSelector(selector.orEmpty())
        val arr = JSONArray()
        var cur = el.previousElementSibling()
        while (cur != null) {
            if (sel.isEmpty() || matchesElementSafe(cur, sel)) {
                arr.put(registerNode(docId, cur))
            }
            cur = cur.previousElementSibling()
        }
        return arr.toString()
    }

    fun tagName(docId: Int, nodeId: Int): String =
        getElement(docId, nodeId)?.tagName().orEmpty()

    /**
     * Stateless JSON-only HTML query helper (`__nativeHtmlQuery(html, selector, op, arg): String`)
     * returning strictly primitive JSON strings so release R8 minification can never fail converting
     * custom Kotlin/Java objects across the QuickJS JNI boundary.
     */
    fun queryHtmlJson(html: String, selector: String, op: String, arg: String): String {
        val doc = runCatching { Jsoup.parse(html) }.getOrNull()
            ?: return JSONObject().put("ok", false).put("error", "Failed to parse HTML").toString()
        val elements = runCatching {
            val clean = selector.trim()
            if (clean.isEmpty()) org.jsoup.select.Elements(doc) else doc.select(clean)
        }.getOrElse {
            return JSONObject().put("ok", false).put("error", it.message ?: "Invalid CSS selector").toString()
        }
        val normalizedOp = op.trim().lowercase()
        return when (normalizedOp) {
            "count" -> JSONObject().put("ok", true).put("count", elements.size).toString()
            "text" -> JSONObject()
                .put("ok", true)
                .put("value", elements.joinToString("") { it.text() })
                .toString()
            "attr" -> {
                val attrName = arg.trim()
                val first = elements.firstOrNull()
                val found = first != null && attrName.isNotEmpty() && first.hasAttr(attrName)
                JSONObject()
                    .put("ok", true)
                    .put("found", found)
                    .put("value", if (found) first.attr(attrName) else JSONObject.NULL)
                    .toString()
            }
            "html" -> JSONObject()
                .put("ok", true)
                .put("value", elements.firstOrNull()?.html().orEmpty())
                .toString()
            "outerhtml" -> JSONObject()
                .put("ok", true)
                .put("value", elements.firstOrNull()?.outerHtml().orEmpty())
                .toString()
            "eq" -> {
                val idx = arg.trim().toIntOrNull() ?: 0
                val el = elements.getOrNull(if (idx < 0) elements.size + idx else idx)
                JSONObject()
                    .put("ok", true)
                    .put("found", el != null)
                    .put("text", el?.text().orEmpty())
                    .put("html", el?.html().orEmpty())
                    .toString()
            }
            else -> {
                val items = JSONArray()
                elements.forEach { el ->
                    val attrs = JSONObject()
                    el.attributes().forEach { a -> attrs.put(a.key, a.value) }
                    items.put(
                        JSONObject()
                            .put("tag", el.tagName())
                            .put("text", el.text())
                            .put("html", el.html())
                            .put("attrs", attrs),
                    )
                }
                JSONObject().put("ok", true).put("items", items).toString()
            }
        }
    }

    fun clear() {
        docs.clear()
        nodeTables.clear()
        nodeReverseTables.clear()
    }

    companion object {
        const val NULL_SENTINEL = "__OMNI_NULL__"
        private val JQUERY_FIRST_REGEX = Regex(""":first(?![\w-])""")
        private val CONTAINS_QUOTED_REGEX = Regex(""":(contains|containsOwn)\(\s*(['"])(.*?)\2\s*\)""", RegexOption.IGNORE_CASE)
    }
}

/**
 * Per-plugin OkHttp [Call] & delay tracker ensuring that when a plugin hits its hard timeout,
 * calls `clearTimeout(id)`, or a JS [AbortController] aborts a request, every in-flight socket
 * and coroutine timer is cancelled immediately so `Promise.all` and `QuickJs` never stall.
 */
internal class JsPluginCallTracker {
    private val cancelled = AtomicBoolean(false)
    private val activeCalls = CopyOnWriteArraySet<Call>()
    private val callsByRequestId = ConcurrentHashMap<String, Call>()
    private val delaySignals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val cancelledDelayIds = ConcurrentHashMap.newKeySet<String>()

    val isCancelled: Boolean
        get() = cancelled.get()

    suspend fun awaitDelay(delayMs: Long, timerId: String): Boolean {
        val cleanId = timerId.trim().ifEmpty { "anon_${System.nanoTime()}" }
        if (cancelled.get() || cancelledDelayIds.remove(cleanId)) return false
        if (delayMs <= 0L) return true
        val signal = CompletableDeferred<Boolean>()
        delaySignals[cleanId] = signal
        if (cancelled.get() || cancelledDelayIds.remove(cleanId)) {
            delaySignals.remove(cleanId, signal)
            return false
        }
        return try {
            val earlyCancelled = withTimeoutOrNull(delayMs) {
                signal.await()
            }
            earlyCancelled ?: !cancelled.get()
        } finally {
            delaySignals.remove(cleanId, signal)
        }
    }

    fun cancelDelay(timerId: String) {
        val cleanId = timerId.trim()
        if (cleanId.isEmpty()) return
        cancelledDelayIds.add(cleanId)
        delaySignals.remove(cleanId)?.complete(false)
    }

    fun register(call: Call, requestId: String? = null): Boolean {
        if (cancelled.get()) {
            runCatching { call.cancel() }
            return false
        }
        activeCalls.add(call)
        if (!requestId.isNullOrBlank()) {
            callsByRequestId[requestId] = call
        }
        if (cancelled.get()) {
            unregister(call, requestId)
            runCatching { call.cancel() }
            return false
        }
        return true
    }

    fun unregister(call: Call, requestId: String? = null) {
        activeCalls.remove(call)
        if (!requestId.isNullOrBlank()) {
            callsByRequestId.remove(requestId, call)
        }
    }

    fun cancelByRequestId(requestId: String) {
        val clean = requestId.trim()
        if (clean.isEmpty()) return
        val call = callsByRequestId.remove(clean) ?: return
        activeCalls.remove(call)
        runCatching { call.cancel() }
    }

    fun cancelAll() {
        cancelled.set(true)
        val snapshot = ArrayList<Call>(activeCalls.size + callsByRequestId.size)
        snapshot.addAll(activeCalls)
        snapshot.addAll(callsByRequestId.values)
        activeCalls.clear()
        callsByRequestId.clear()
        val delaySnapshot = ArrayList<CompletableDeferred<Boolean>>(delaySignals.values)
        delaySignals.clear()
        delaySnapshot.forEach { it.complete(false) }
        snapshot.forEach { call ->
            runCatching { call.cancel() }
        }
    }
}

/**
 * Native HTTP `fetch` bridge backed by OmniStream's DoH-enabled [OkHttpClient].
 * Accepts and returns ONLY primitive JSON [String] payloads across the QuickJS bridge.
 */
internal class JsPluginHttpBridge(
    baseHttpClient: OkHttpClient,
    private val perRequestTimeoutMs: Long = 15_000L,
) {
    private val followClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(perRequestTimeoutMs.coerceAtMost(8_000L), TimeUnit.MILLISECONDS)
        .readTimeout(perRequestTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(6_000L, TimeUnit.MILLISECONDS)
        .callTimeout(perRequestTimeoutMs.coerceAtMost(15_000L), TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .build()

    private val manualRedirectClient: OkHttpClient = followClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * Unified single-JSON-string entry point (`__nativeFetch(requestJson: String): String`).
     */
    suspend fun fetchFromRequestJson(
        requestJson: String,
        callTracker: JsPluginCallTracker? = null,
    ): String {
        val parsed = runCatching { JSONObject(requestJson) }.getOrNull()
        val url = parsed?.optString("url").orEmpty().trim()
        return fetch(url, requestJson, callTracker)
    }

    suspend fun fetch(
        url: String,
        optionsJson: String?,
        callTracker: JsPluginCallTracker? = null,
    ): String = withContext(Dispatchers.IO) {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(url)
            ?: return@withContext JSONObject().apply {
                put("ok", false)
                put("status", 0)
                put("statusText", "Blocked non-HTTPS URL")
                put("url", url)
                put("headers", JSONObject())
                put("body", "")
                put("error", "Non-HTTPS or unsafe URL rejected: $url")
            }.toString()

        if (callTracker?.isCancelled == true) {
            return@withContext abortedFetchJson(safeUrl, "Plugin request aborted")
        }

        val opts = if (!optionsJson.isNullOrBlank()) {
            runCatching { JSONObject(optionsJson) }.getOrNull()
        } else {
            null
        }
        val method = opts?.optString("method", "GET")?.trim()?.uppercase().orEmpty().ifBlank { "GET" }
        val redirectMode = opts?.optString("redirect", "follow")?.trim()?.lowercase().orEmpty()
        val requestId = opts?.optString("requestId", "")?.trim()?.takeIf { it.isNotEmpty() }
        val bodyStr = if (opts != null && opts.has("body") && !opts.isNull("body")) {
            opts.optString("body", "")
        } else {
            null
        }

        val reqBuilder = Request.Builder().url(safeUrl)
        var contentTypeHeader: String? = null
        var hasUserAgent = false
        var hasAccept = false
        val headersObj = opts?.optJSONObject("headers")
        if (headersObj != null) {
            val keys = headersObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()?.trim().orEmpty()
                val v = headersObj.opt(k)?.toString()?.trim().orEmpty()
                if (k.isNotEmpty() && v.isNotEmpty() && !k.equals("Host", ignoreCase = true)) {
                    if (k.equals("Content-Type", ignoreCase = true)) contentTypeHeader = v
                    if (k.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                    if (k.equals("Accept", ignoreCase = true)) hasAccept = true
                    runCatching { reqBuilder.header(k, v) }
                }
            }
        }
        if (!hasUserAgent) {
            reqBuilder.header("User-Agent", DEFAULT_BROWSER_UA)
        }
        if (!hasAccept) {
            reqBuilder.header("Accept", "*/*")
        }

        when (method) {
            "HEAD" -> reqBuilder.head()
            "POST", "PUT", "PATCH" -> {
                val mediaType = (contentTypeHeader ?: "application/x-www-form-urlencoded; charset=utf-8").toMediaTypeOrNull()
                reqBuilder.method(method, (bodyStr ?: "").toRequestBody(mediaType))
            }
            "DELETE" -> {
                if (bodyStr != null) {
                    val mediaType = (contentTypeHeader ?: "application/json; charset=utf-8").toMediaTypeOrNull()
                    reqBuilder.delete(bodyStr.toRequestBody(mediaType))
                } else {
                    reqBuilder.delete()
                }
            }
            else -> reqBuilder.get()
        }

        val client = if (redirectMode == "manual") manualRedirectClient else followClient
        val call = client.newCall(reqBuilder.build())
        if (callTracker != null && !callTracker.register(call, requestId)) {
            return@withContext abortedFetchJson(safeUrl, "Plugin execution timed out or aborted")
        }
        try {
            call.awaitCancellable().use { response ->
                val rawBytes = response.body?.byteStream()?.use { stream ->
                    val baos = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (total < MAX_FETCH_BODY_BYTES) {
                        if (!currentCoroutineContext().isActive || call.isCanceled() || callTracker?.isCancelled == true) {
                            throw CancellationException("Plugin fetch cancelled during body read")
                        }
                        val read = stream.read(buf, 0, minOf(buf.size, MAX_FETCH_BODY_BYTES - total))
                        if (read <= 0) break
                        baos.write(buf, 0, read)
                        total += read
                    }
                    baos.toByteArray()
                } ?: ByteArray(0)

                val respHeaders = JSONObject()
                for (i in 0 until response.headers.size) {
                    val name = response.headers.name(i).lowercase()
                    val value = response.headers.value(i)
                    if (respHeaders.has(name)) {
                        respHeaders.put(name, "${respHeaders.optString(name)}, $value")
                    } else {
                        respHeaders.put(name, value)
                    }
                }

                JSONObject().apply {
                    put("ok", response.isSuccessful)
                    put("status", response.code)
                    put("statusText", response.message)
                    put("url", response.request.url.toString())
                    put("headers", respHeaders)
                    put("body", String(rawBytes, StandardCharsets.UTF_8))
                }.toString()
            }
        } catch (ce: CancellationException) {
            runCatching { call.cancel() }
            throw ce
        } catch (e: Exception) {
            if (call.isCanceled()) {
                return@withContext abortedFetchJson(safeUrl, e.message ?: "Request aborted")
            }
            AppLogger.d("JsPluginHttpBridge", "fetch($safeUrl) failed: ${e.message}")
            JSONObject().apply {
                put("ok", false)
                put("status", 0)
                put("statusText", e.message ?: "Network error")
                put("url", safeUrl)
                put("headers", JSONObject())
                put("body", "")
                put("error", e.message ?: "Network error")
            }.toString()
        } finally {
            callTracker?.unregister(call, requestId)
        }
    }

    private fun abortedFetchJson(url: String, message: String): String = JSONObject().apply {
        put("ok", false)
        put("status", 0)
        put("statusText", message)
        put("url", url)
        put("headers", JSONObject())
        put("body", "")
        put("aborted", true)
        put("error", message)
    }.toString()

    companion object {
        private const val MAX_FETCH_BODY_BYTES = 2 * 1024 * 1024
        private const val DEFAULT_BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}

/**
 * Native cryptography & encoding helpers powering `atob`, `btoa`, `Buffer`, and `CryptoJS`
 * inside the QuickJS plugin sandbox.
 */
internal object JsPluginCryptoBridge {

    fun btoa(input: String): String =
        Base64.getEncoder().encodeToString(input.toByteArray(StandardCharsets.ISO_8859_1))

    fun atob(input: String): String {
        val cleaned = input.replace(Regex("\\s+"), "")
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        return String(Base64.getDecoder().decode(padded), StandardCharsets.ISO_8859_1)
    }

    fun base64EncodeUtf8(input: String): String =
        Base64.getEncoder().encodeToString(input.toByteArray(StandardCharsets.UTF_8))

    fun base64DecodeUtf8(input: String): String {
        val cleaned = input.replace(Regex("\\s+"), "")
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        return String(Base64.getDecoder().decode(padded), StandardCharsets.UTF_8)
    }

    fun hashHex(algorithm: String, input: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun hashBytesHex(algorithm: String, dataHex: String): String {
        val bytes = hexToBytes(dataHex)
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun hmacBytesHex(algorithm: String, dataHex: String, keyHex: String): String {
        val bytes = hexToBytes(dataHex)
        val keyBytes = hexToBytes(keyHex)
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(if (keyBytes.isNotEmpty()) keyBytes else ByteArray(1), algorithm))
        return mac.doFinal(bytes).joinToString("") { "%02x".format(it) }
    }

    fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount.coerceIn(0, 4096))
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Decrypts AES ciphertext supporting both:
     * 1. OpenSSL salted Base64 passphrase format (`"Salted__" + 8-byte salt + ciphertext`, EVP_BytesToKey MD5),
     * 2. Explicit hex key + optional hex IV with CBC/ECB + Pkcs7/NoPadding.
     */
    fun aesDecrypt(
        ciphertextBase64: String,
        keyOrPassphrase: String,
        isRawKeyHex: Boolean,
        ivHex: String?,
        mode: String = "CBC",
        padding: String = "PKCS5Padding",
    ): String {
        return runCatching {
            val rawBytes = Base64.getDecoder().decode(ciphertextBase64.replace(Regex("\\s+"), ""))
            val effectiveMode = if (mode.equals("ECB", ignoreCase = true)) "ECB" else "CBC"
            val effectivePadding = if (padding.contains("No", ignoreCase = true)) "NoPadding" else "PKCS5Padding"

            val (keyBytes, ivBytes, cipherBytes) = if (!isRawKeyHex &&
                rawBytes.size > 16 &&
                String(rawBytes, 0, 8, StandardCharsets.US_ASCII) == "Salted__"
            ) {
                val salt = rawBytes.copyOfRange(8, 16)
                val derived = evpBytesToKey(keyOrPassphrase.toByteArray(StandardCharsets.UTF_8), salt, 32, 16)
                Triple(derived.first, derived.second, rawBytes.copyOfRange(16, rawBytes.size))
            } else if (isRawKeyHex) {
                val k = hexToBytes(keyOrPassphrase)
                val iv = ivHex?.takeIf { it.isNotBlank() }?.let { hexToBytes(it) } ?: ByteArray(16)
                Triple(normalizeAesKey(k), iv, rawBytes)
            } else {
                val k = normalizeAesKey(keyOrPassphrase.toByteArray(StandardCharsets.UTF_8))
                val iv = ivHex?.takeIf { it.isNotBlank() }?.let { hexToBytes(it) } ?: ByteArray(16)
                Triple(k, iv, rawBytes)
            }

            val cipher = Cipher.getInstance("AES/$effectiveMode/$effectivePadding")
            val secretKey = SecretKeySpec(keyBytes, "AES")
            if (effectiveMode == "CBC") {
                cipher.init(Cipher.DECRYPT_MODE, secretKey, IvParameterSpec(ivBytes))
            } else {
                cipher.init(Cipher.DECRYPT_MODE, secretKey)
            }
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        }.getOrElse { "" }
    }

    fun aesEncrypt(
        plaintext: String,
        keyOrPassphrase: String,
        isRawKeyHex: Boolean,
        ivHex: String?,
        mode: String = "CBC",
        padding: String = "PKCS5Padding",
    ): String {
        return runCatching {
            val plainBytes = plaintext.toByteArray(StandardCharsets.UTF_8)
            val effectiveMode = if (mode.equals("ECB", ignoreCase = true)) "ECB" else "CBC"
            val effectivePadding = if (padding.contains("No", ignoreCase = true)) "NoPadding" else "PKCS5Padding"

            if (!isRawKeyHex && ivHex.isNullOrBlank()) {
                val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }
                val (keyBytes, ivBytes) = evpBytesToKey(keyOrPassphrase.toByteArray(StandardCharsets.UTF_8), salt, 32, 16)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
                val encrypted = cipher.doFinal(plainBytes)
                val header = "Salted__".toByteArray(StandardCharsets.US_ASCII)
                val combined = ByteArray(header.size + salt.size + encrypted.size)
                System.arraycopy(header, 0, combined, 0, header.size)
                System.arraycopy(salt, 0, combined, header.size, salt.size)
                System.arraycopy(encrypted, 0, combined, header.size + salt.size, encrypted.size)
                return Base64.getEncoder().encodeToString(combined)
            }

            val keyBytes = if (isRawKeyHex) {
                normalizeAesKey(hexToBytes(keyOrPassphrase))
            } else {
                normalizeAesKey(keyOrPassphrase.toByteArray(StandardCharsets.UTF_8))
            }
            val ivBytes = ivHex?.takeIf { it.isNotBlank() }?.let { hexToBytes(it) } ?: ByteArray(16)
            val cipher = Cipher.getInstance("AES/$effectiveMode/$effectivePadding")
            val secretKey = SecretKeySpec(keyBytes, "AES")
            if (effectiveMode == "CBC") {
                cipher.init(Cipher.ENCRYPT_MODE, secretKey, IvParameterSpec(ivBytes))
            } else {
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            }
            Base64.getEncoder().encodeToString(cipher.doFinal(plainBytes))
        }.getOrElse { "" }
    }

    private fun evpBytesToKey(password: ByteArray, salt: ByteArray, keyLen: Int, ivLen: Int): Pair<ByteArray, ByteArray> {
        val md5 = MessageDigest.getInstance("MD5")
        val derived = ByteArray(keyLen + ivLen)
        var offset = 0
        var prev = ByteArray(0)
        while (offset < derived.size) {
            md5.reset()
            md5.update(prev)
            md5.update(password)
            md5.update(salt)
            prev = md5.digest()
            val copyLen = minOf(prev.size, derived.size - offset)
            System.arraycopy(prev, 0, derived, offset, copyLen)
            offset += copyLen
        }
        return derived.copyOfRange(0, keyLen) to derived.copyOfRange(keyLen, keyLen + ivLen)
    }

    private fun normalizeAesKey(raw: ByteArray): ByteArray = when {
        raw.size == 16 || raw.size == 24 || raw.size == 32 -> raw
        raw.size < 16 -> raw.copyOf(16)
        raw.size < 24 -> raw.copyOf(24)
        else -> raw.copyOf(32)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val len = clean.length / 2
        val out = ByteArray(len)
        for (i in 0 until len) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}

/**
 * Standard JavaScript runtime bootstrap injected into every QuickJS plugin sandbox,
 * providing `fetch`, `axios`, `cheerio`, `CryptoJS`, `atob`/`btoa`, `URL`, `URLSearchParams`,
 * `Buffer`, `console`, and CommonJS `require(...)`.
 */
internal object JsPluginBootstrapScript {
    val SOURCE: String = """
        (function(g) {
          'use strict';
          var NULL_SENTINEL = '${JsoupDomRegistry.NULL_SENTINEL}';

          g.console = {
            log: function() { __omniLog('D', Array.prototype.slice.call(arguments).map(String).join(' ')); },
            info: function() { __omniLog('D', Array.prototype.slice.call(arguments).map(String).join(' ')); },
            debug: function() { __omniLog('D', Array.prototype.slice.call(arguments).map(String).join(' ')); },
            warn: function() { __omniLog('W', Array.prototype.slice.call(arguments).map(String).join(' ')); },
            error: function() { __omniLog('E', Array.prototype.slice.call(arguments).map(String).join(' ')); }
          };

          g.atob = function(s) { return __omniAtob(String(s || '')); };
          g.btoa = function(s) { return __omniBtoa(String(s || '')); };

          // Real coroutine-backed setTimeout/clearTimeout & AbortController/AbortSignal shims
          var _timerSeq = 1;
          var _activeTimers = {};
          g.setTimeout = function(fn, ms) {
            var id = _timerSeq++;
            var delayMs = Number(ms);
            if (!isFinite(delayMs) || delayMs < 0) delayMs = 0;
            var extraArgs = Array.prototype.slice.call(arguments, 2);
            _activeTimers[id] = true;
            if (typeof fn === 'function') {
              var waitPromise = (delayMs > 0 && typeof __omniDelay === 'function')
                ? __omniDelay(delayMs, String(id))
                : Promise.resolve(true);
              waitPromise.then(function(completed) {
                if (completed !== false && _activeTimers[id]) {
                  delete _activeTimers[id];
                  try { fn.apply(g, extraArgs); } catch (_) {}
                }
              });
            }
            return id;
          };
          g.clearTimeout = function(id) {
            delete _activeTimers[id];
            if (typeof __omniCancelDelay === 'function') {
              try { __omniCancelDelay(String(id)); } catch (_) {}
            }
          };
          g.clearInterval = g.clearTimeout;
          g.queueMicrotask = function(fn) {
            if (typeof fn === 'function') {
              Promise.resolve().then(fn);
            }
          };

          function AbortSignalShim() {
            this.aborted = false;
            this.reason = undefined;
            this._listeners = [];
          }
          AbortSignalShim.prototype.addEventListener = function(type, fn) {
            if (type === 'abort' && typeof fn === 'function') {
              if (this.aborted) {
                try { fn({ type: 'abort', target: this }); } catch (_) {}
              } else {
                this._listeners.push(fn);
              }
            }
          };
          AbortSignalShim.prototype.removeEventListener = function(type, fn) {
            if (type === 'abort') {
              this._listeners = this._listeners.filter(function(cb) { return cb !== fn; });
            }
          };
          AbortSignalShim.prototype._triggerAbort = function(reason) {
            if (this.aborted) return;
            this.aborted = true;
            var abortErr = reason !== undefined ? reason : new Error('The operation was aborted');
            if (abortErr && typeof abortErr === 'object' && !abortErr.name) abortErr.name = 'AbortError';
            this.reason = abortErr;
            var listeners = this._listeners.slice();
            this._listeners = [];
            for (var i = 0; i < listeners.length; i++) {
              try { listeners[i]({ type: 'abort', target: this }); } catch (_) {}
            }
          };
          g.AbortController = function() {
            this.signal = new AbortSignalShim();
            var sig = this.signal;
            this.abort = function(reason) { sig._triggerAbort(reason); };
          };
          g.AbortSignal = {
            timeout: function(ms) {
              var ac = new g.AbortController();
              g.setTimeout(function() {
                var err = new Error('Signal timed out after ' + Number(ms || 0) + 'ms');
                err.name = 'TimeoutError';
                ac.abort(err);
              }, ms);
              return ac.signal;
            },
            abort: function(reason) {
              var ac = new g.AbortController();
              ac.abort(reason);
              return ac.signal;
            }
          };

          function HeadersShim(init) {
            this._map = {};
            if (init instanceof HeadersShim) {
              var prevKeys = Object.keys(init._map);
              for (var p = 0; p < prevKeys.length; p++) {
                this._map[prevKeys[p]] = init._map[prevKeys[p]];
              }
            } else if (Array.isArray(init)) {
              for (var a = 0; a < init.length; a++) {
                if (Array.isArray(init[a]) && init[a].length >= 2) {
                  this._map[String(init[a][0]).toLowerCase()] = String(init[a][1]);
                }
              }
            } else if (init && typeof init === 'object') {
              var keys = Object.keys(init);
              for (var i = 0; i < keys.length; i++) {
                this._map[keys[i].toLowerCase()] = String(init[keys[i]]);
              }
            }
          }
          HeadersShim.prototype.get = function(name) {
            var k = String(name || '').toLowerCase();
            return Object.prototype.hasOwnProperty.call(this._map, k) ? this._map[k] : null;
          };
          HeadersShim.prototype.has = function(name) {
            return Object.prototype.hasOwnProperty.call(this._map, String(name || '').toLowerCase());
          };
          HeadersShim.prototype.set = function(name, value) {
            this._map[String(name || '').toLowerCase()] = String(value);
          };
          HeadersShim.prototype.append = function(name, value) {
            var k = String(name || '').toLowerCase();
            this._map[k] = Object.prototype.hasOwnProperty.call(this._map, k)
              ? (this._map[k] + ', ' + String(value))
              : String(value);
          };
          HeadersShim.prototype.delete = function(name) {
            delete this._map[String(name || '').toLowerCase()];
          };
          HeadersShim.prototype.forEach = function(cb) {
            var keys = Object.keys(this._map);
            for (var i = 0; i < keys.length; i++) cb(this._map[keys[i]], keys[i], this);
          };
          HeadersShim.prototype.entries = function() {
            var self = this;
            return Object.keys(this._map).map(function(k) { return [k, self._map[k]]; });
          };
          g.Headers = HeadersShim;

          function ResponseShim(body, init) {
            var cfg = init || {};
            this._body = body !== undefined && body !== null ? String(body) : '';
            this.status = typeof cfg.status === 'number' ? cfg.status : 200;
            this.statusText = cfg.statusText !== undefined ? String(cfg.statusText) : (this.status >= 200 && this.status < 300 ? 'OK' : '');
            this.ok = cfg.ok !== undefined ? !!cfg.ok : (this.status >= 200 && this.status < 300);
            this.url = cfg.url !== undefined ? String(cfg.url) : '';
            this.headers = cfg.headers instanceof HeadersShim ? cfg.headers : new HeadersShim(cfg.headers || {});
            this.redirected = !!cfg.redirected;
            this.type = 'basic';
          }
          ResponseShim.prototype.text = async function() { return this._body; };
          ResponseShim.prototype.json = async function() { return JSON.parse(this._body); };
          ResponseShim.prototype.clone = function() {
            return new ResponseShim(this._body, {
              status: this.status,
              statusText: this.statusText,
              ok: this.ok,
              url: this.url,
              headers: this.headers,
              redirected: this.redirected
            });
          };
          g.Response = ResponseShim;

          var _fetchReqSeq = 1;
          g.fetch = async function(input, init) {
            var url = typeof input === 'string' ? input : (input && input.url ? String(input.url) : String(input));
            var opts = init || {};
            var signal = opts.signal || (input && input.signal) || null;
            if (signal && signal.aborted) {
              var preAbortErr = (signal.reason instanceof Error) ? signal.reason : new Error('The operation was aborted');
              preAbortErr.name = preAbortErr.name || 'AbortError';
              throw preAbortErr;
            }
            var reqId = 'req_' + (_fetchReqSeq++);
            var onAbort = null;
            if (signal && typeof signal.addEventListener === 'function') {
              onAbort = function() {
                if (typeof __omniAbortFetch === 'function') {
                  try { __omniAbortFetch(reqId); } catch (_) {}
                }
              };
              signal.addEventListener('abort', onAbort);
            }
            var normalizedHeaders = opts.headers instanceof HeadersShim
              ? opts.headers._map
              : (opts.headers ? new HeadersShim(opts.headers)._map : {});
            var requestJson = JSON.stringify({
              url: url,
              method: opts.method || 'GET',
              headers: normalizedHeaders,
              body: opts.body !== undefined && opts.body !== null ? String(opts.body) : null,
              redirect: opts.redirect || 'follow',
              requestId: reqId
            });
            try {
              var rawJson = typeof __nativeFetch === 'function'
                ? await __nativeFetch(requestJson)
                : await __omniFetch(url, requestJson);
              if (signal && signal.aborted) {
                var postAbortErr = (signal.reason instanceof Error) ? signal.reason : new Error('The operation was aborted');
                postAbortErr.name = postAbortErr.name || 'AbortError';
                throw postAbortErr;
              }
              var res = JSON.parse(rawJson);
              if (res.aborted) {
                var abortedErr = new Error(res.error || 'The operation was aborted');
                abortedErr.name = 'AbortError';
                throw abortedErr;
              }
              return new ResponseShim(res.body || '', {
                ok: !!res.ok,
                status: res.status || 0,
                statusText: res.statusText || '',
                url: res.url || url,
                headers: res.headers || {},
                redirected: !!(res.url && res.url !== url)
              });
            } finally {
              if (signal && onAbort && typeof signal.removeEventListener === 'function') {
                signal.removeEventListener('abort', onAbort);
              }
            }
          };

          function URLSearchParamsShim(init) {
            this._entries = [];
            if (typeof init === 'string') {
              var q = init.replace(/^\?/, '');
              if (q) {
                var parts = q.split('&');
                for (var i = 0; i < parts.length; i++) {
                  if (!parts[i]) continue;
                  var eq = parts[i].indexOf('=');
                  if (eq >= 0) {
                    this._entries.push([
                      decodeURIComponent(parts[i].slice(0, eq).replace(/\+/g, ' ')),
                      decodeURIComponent(parts[i].slice(eq + 1).replace(/\+/g, ' '))
                    ]);
                  } else {
                    this._entries.push([decodeURIComponent(parts[i].replace(/\+/g, ' ')), '']);
                  }
                }
              }
            } else if (init && typeof init === 'object') {
              var keys = Object.keys(init);
              for (var j = 0; j < keys.length; j++) {
                this._entries.push([keys[j], String(init[keys[j]])]);
              }
            }
          }
          URLSearchParamsShim.prototype.append = function(k, v) { this._entries.push([String(k), String(v)]); };
          URLSearchParamsShim.prototype.set = function(k, v) {
            var key = String(k);
            this._entries = this._entries.filter(function(e) { return e[0] !== key; });
            this._entries.push([key, String(v)]);
          };
          URLSearchParamsShim.prototype.get = function(k) {
            var key = String(k);
            for (var i = 0; i < this._entries.length; i++) {
              if (this._entries[i][0] === key) return this._entries[i][1];
            }
            return null;
          };
          URLSearchParamsShim.prototype.has = function(k) { return this.get(k) !== null; };
          URLSearchParamsShim.prototype.delete = function(k) {
            var key = String(k);
            this._entries = this._entries.filter(function(e) { return e[0] !== key; });
          };
          URLSearchParamsShim.prototype.toString = function() {
            return this._entries.map(function(e) {
              return encodeURIComponent(e[0]) + '=' + encodeURIComponent(e[1]);
            }).join('&');
          };
          g.URLSearchParams = URLSearchParamsShim;

          function URLShim(url, base) {
            var full = String(url || '');
            if (base && !/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(full)) {
              var b = String(base);
              if (full.startsWith('//')) {
                full = (b.match(/^([a-zA-Z]+:)/) || ['', 'https:'])[1] + full;
              } else if (full.startsWith('/')) {
                var mOrigin = b.match(/^([a-zA-Z]+:\/\/[^\/]+)/);
                full = (mOrigin ? mOrigin[1] : '') + full;
              } else {
                var stripped = b.split('?')[0].split('#')[0];
                var dir = stripped.slice(0, stripped.lastIndexOf('/') + 1);
                full = dir + full.replace(/^\.\//, '');
              }
            }
            var m = full.match(/^([a-zA-Z][a-zA-Z0-9+.-]*:)\/\/([^\/?#]+)([^?#]*)(\?[^#]*)?(#.*)?$/);
            this.href = full;
            this.protocol = m ? m[1] : 'https:';
            this.host = m ? m[2] : '';
            var hostParts = this.host.split(':');
            this.hostname = hostParts[0] || '';
            this.port = hostParts[1] || '';
            this.origin = this.protocol + '//' + this.host;
            this.pathname = m && m[3] ? m[3] : '/';
            this.search = m && m[4] ? m[4] : '';
            this.hash = m && m[5] ? m[5] : '';
            this.searchParams = new URLSearchParamsShim(this.search);
          }
          URLShim.prototype.toString = function() {
            var q = this.searchParams.toString();
            return this.origin + this.pathname + (q ? '?' + q : '') + this.hash;
          };
          g.URL = URLShim;

          // UTF-8 / byte conversion utilities shared across TextEncoder, TextDecoder, Buffer, CryptoJS & crypto.subtle
          function utf8EncodeBytes(str) {
            var s = String(str === undefined || str === null ? '' : str);
            var out = [];
            for (var i = 0; i < s.length; i++) {
              var code = s.charCodeAt(i);
              if (code < 0x80) {
                out.push(code);
              } else if (code < 0x800) {
                out.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f));
              } else if (code < 0xd800 || code >= 0xe000) {
                out.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f));
              } else {
                i++;
                var cp = 0x10000 + (((code & 0x3ff) << 10) | (s.charCodeAt(i) & 0x3ff));
                out.push(
                  0xf0 | (cp >> 18),
                  0x80 | ((cp >> 12) & 0x3f),
                  0x80 | ((cp >> 6) & 0x3f),
                  0x80 | (cp & 0x3f)
                );
              }
            }
            return new Uint8Array(out);
          }

          function utf8DecodeBytes(u8) {
            var out = '';
            var i = 0;
            while (i < u8.length) {
              var c = u8[i++];
              if (c < 0x80) {
                out += String.fromCharCode(c);
              } else if ((c & 0xe0) === 0xc0 && i < u8.length) {
                var c2 = u8[i++];
                out += String.fromCharCode(((c & 0x1f) << 6) | (c2 & 0x3f));
              } else if ((c & 0xf0) === 0xe0 && i + 1 < u8.length) {
                var d2 = u8[i++];
                var d3 = u8[i++];
                out += String.fromCharCode(((c & 0x0f) << 12) | ((d2 & 0x3f) << 6) | (d3 & 0x3f));
              } else if ((c & 0xf8) === 0xf0 && i + 2 < u8.length) {
                var e2 = u8[i++];
                var e3 = u8[i++];
                var e4 = u8[i++];
                var cp = (((c & 0x07) << 18) | ((e2 & 0x3f) << 12) | ((e3 & 0x3f) << 6) | (e4 & 0x3f)) - 0x10000;
                out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
              } else {
                out += '\ufffd';
              }
            }
            return out;
          }

          function bytesToHex(u8) {
            var hex = '';
            for (var i = 0; i < u8.length; i++) {
              var h = (u8[i] & 0xff).toString(16);
              hex += (h.length === 1 ? '0' : '') + h;
            }
            return hex;
          }

          function hexToBytes(hexStr) {
            var clean = String(hexStr || '').replace(/[^0-9a-fA-F]/g, '');
            var len = Math.floor(clean.length / 2);
            var out = new Uint8Array(len);
            for (var i = 0; i < len; i++) {
              out[i] = parseInt(clean.substr(i * 2, 2), 16) & 0xff;
            }
            return out;
          }

          function bytesToBase64(u8) {
            var bin = '';
            for (var i = 0; i < u8.length; i++) {
              bin += String.fromCharCode(u8[i] & 0xff);
            }
            return __omniBtoa(bin);
          }

          function base64ToBytes(b64Str) {
            var clean = String(b64Str || '').replace(/-/g, '+').replace(/_/g, '/');
            var bin = __omniAtob(clean);
            var out = new Uint8Array(bin.length);
            for (var i = 0; i < bin.length; i++) {
              out[i] = bin.charCodeAt(i) & 0xff;
            }
            return out;
          }

          function encodeTextWith(str, encoding) {
            var enc = String(encoding || 'utf8').toLowerCase().replace('-', '');
            var text = String(str === undefined || str === null ? '' : str);
            if (enc === 'base64' || enc === 'base64url') return base64ToBytes(text);
            if (enc === 'hex') return hexToBytes(text);
            if (enc === 'latin1' || enc === 'binary' || enc === 'ascii') {
              var arr = new Uint8Array(text.length);
              for (var i = 0; i < text.length; i++) {
                arr[i] = enc === 'ascii' ? (text.charCodeAt(i) & 0x7f) : (text.charCodeAt(i) & 0xff);
              }
              return arr;
            }
            return utf8EncodeBytes(text);
          }

          function decodeBytesWith(u8, encoding) {
            var enc = String(encoding || 'utf8').toLowerCase().replace('-', '');
            if (enc === 'base64') return bytesToBase64(u8);
            if (enc === 'base64url') return bytesToBase64(u8).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
            if (enc === 'hex') return bytesToHex(u8);
            if (enc === 'latin1' || enc === 'binary' || enc === 'ascii') {
              var out = '';
              for (var i = 0; i < u8.length; i++) {
                out += String.fromCharCode(enc === 'ascii' ? (u8[i] & 0x7f) : (u8[i] & 0xff));
              }
              return out;
            }
            return utf8DecodeBytes(u8);
          }

          function toUint8Array(input) {
            if (input instanceof BufferShim) return input._u8;
            if (input instanceof Uint8Array) return input;
            if (input && input.buffer instanceof ArrayBuffer) {
              return new Uint8Array(input.buffer, input.byteOffset || 0, input.byteLength || input.buffer.byteLength);
            }
            if (input instanceof ArrayBuffer) return new Uint8Array(input);
            if (Array.isArray(input)) {
              var arr = new Uint8Array(input.length);
              for (var i = 0; i < input.length; i++) arr[i] = Number(input[i]) & 0xff;
              return arr;
            }
            return utf8EncodeBytes(String(input === undefined || input === null ? '' : input));
          }

          g.TextEncoder = function() {};
          g.TextEncoder.prototype.encode = function(str) {
            return utf8EncodeBytes(str === undefined ? '' : str);
          };
          g.TextDecoder = function(label) {
            this.encoding = String(label || 'utf-8').toLowerCase();
          };
          g.TextDecoder.prototype.decode = function(input) {
            return utf8DecodeBytes(toUint8Array(input || new Uint8Array(0)));
          };

          // Complete byte-backed Node.js Buffer polyfill
          function BufferShim(bytesOrLen, encoding) {
            if (bytesOrLen instanceof Uint8Array) {
              this._u8 = new Uint8Array(bytesOrLen);
            } else if (typeof bytesOrLen === 'number') {
              this._u8 = new Uint8Array(Math.max(0, bytesOrLen | 0));
            } else if (Array.isArray(bytesOrLen)) {
              this._u8 = toUint8Array(bytesOrLen);
            } else {
              this._u8 = encodeTextWith(bytesOrLen || '', encoding);
            }
            this.length = this._u8.length;
            this.byteLength = this._u8.byteLength;
            this.buffer = this._u8.buffer;
            for (var i = 0; i < this._u8.length; i++) {
              this[i] = this._u8[i];
            }
          }
          BufferShim.isBuffer = function(obj) {
            return obj instanceof BufferShim;
          };
          BufferShim.byteLength = function(input, encoding) {
            if (input instanceof BufferShim || input instanceof Uint8Array) return input.length;
            return encodeTextWith(input || '', encoding).length;
          };
          BufferShim.from = function(input, encodingOrOffset, length) {
            if (input === null || input === undefined) {
              throw new TypeError('The first argument must be of type string or an instance of Buffer, ArrayBuffer, or Array');
            }
            if (typeof input === 'string') {
              return new BufferShim(encodeTextWith(input, encodingOrOffset));
            }
            if (input instanceof BufferShim) {
              return new BufferShim(input._u8);
            }
            if (input instanceof ArrayBuffer) {
              var start = typeof encodingOrOffset === 'number' ? encodingOrOffset : 0;
              var len = typeof length === 'number' ? length : (input.byteLength - start);
              return new BufferShim(new Uint8Array(input, start, len));
            }
            if (input instanceof Uint8Array || Array.isArray(input) || (input && typeof input.length === 'number')) {
              var bytes = new Uint8Array(input.length);
              for (var i = 0; i < input.length; i++) bytes[i] = Number(input[i]) & 0xff;
              return new BufferShim(bytes);
            }
            return new BufferShim(encodeTextWith(String(input), encodingOrOffset));
          };
          BufferShim.alloc = function(size, fill, encoding) {
            var n = Math.max(0, Number(size) || 0) | 0;
            var u8 = new Uint8Array(n);
            if (fill !== undefined && n > 0) {
              if (typeof fill === 'number') {
                u8.fill(fill & 0xff);
              } else {
                var fillBytes = fill instanceof BufferShim ? fill._u8 : encodeTextWith(String(fill), encoding);
                if (fillBytes.length > 0) {
                  for (var i = 0; i < n; i++) {
                    u8[i] = fillBytes[i % fillBytes.length];
                  }
                }
              }
            }
            return new BufferShim(u8);
          };
          BufferShim.allocUnsafe = function(size) {
            return BufferShim.alloc(size);
          };
          BufferShim.concat = function(list, totalLength) {
            if (!Array.isArray(list) || list.length === 0) return new BufferShim(0);
            var chunks = list.map(function(item) { return toUint8Array(item); });
            var sum = 0;
            for (var i = 0; i < chunks.length; i++) sum += chunks[i].length;
            var finalLen = typeof totalLength === 'number' ? Math.max(0, totalLength | 0) : sum;
            var out = new Uint8Array(finalLen);
            var offset = 0;
            for (var j = 0; j < chunks.length && offset < finalLen; j++) {
              var c = chunks[j];
              var copyLen = Math.min(c.length, finalLen - offset);
              out.set(copyLen === c.length ? c : c.subarray(0, copyLen), offset);
              offset += copyLen;
            }
            return new BufferShim(out);
          };
          BufferShim.prototype.toString = function(encoding, start, end) {
            var s = typeof start === 'number' ? Math.max(0, start | 0) : 0;
            var e = typeof end === 'number' ? Math.min(this._u8.length, end | 0) : this._u8.length;
            var view = (s === 0 && e === this._u8.length) ? this._u8 : this._u8.subarray(s, Math.max(s, e));
            return decodeBytesWith(view, encoding);
          };
          BufferShim.prototype.slice = function(start, end) {
            var s = start === undefined ? 0 : (start < 0 ? Math.max(0, this._u8.length + start) : Math.min(this._u8.length, start));
            var e = end === undefined ? this._u8.length : (end < 0 ? Math.max(0, this._u8.length + end) : Math.min(this._u8.length, end));
            return new BufferShim(this._u8.slice(s, Math.max(s, e)));
          };
          BufferShim.prototype.subarray = BufferShim.prototype.slice;
          BufferShim.prototype.readUInt8 = function(offset) { return this._u8[offset | 0] & 0xff; };
          BufferShim.prototype.writeUInt8 = function(val, offset) {
            var idx = offset | 0;
            this._u8[idx] = val & 0xff;
            this[idx] = this._u8[idx];
            return idx + 1;
          };
          BufferShim.prototype.toJSON = function() {
            var data = [];
            for (var i = 0; i < this._u8.length; i++) data.push(this._u8[i]);
            return { type: 'Buffer', data: data };
          };
          g.Buffer = BufferShim;

          // WebCrypto getRandomValues + subtle digest/HMAC polyfill
          g.crypto = {
            getRandomValues: function(typedArray) {
              if (!typedArray || !typedArray.length) return typedArray;
              var byteLen = typedArray.byteLength || typedArray.length;
              var rand = hexToBytes(__omniRandomHex(byteLen));
              var view = new Uint8Array(typedArray.buffer || typedArray, typedArray.byteOffset || 0, byteLen);
              for (var i = 0; i < Math.min(view.length, rand.length); i++) view[i] = rand[i];
              return typedArray;
            },
            subtle: {
              digest: async function(algorithm, data) {
                var name = typeof algorithm === 'string' ? algorithm : (algorithm && algorithm.name ? algorithm.name : 'SHA-256');
                var u8 = toUint8Array(data);
                var hex = __omniHashBytesHex(name.toUpperCase(), bytesToHex(u8));
                return hexToBytes(hex).buffer;
              },
              importKey: async function(format, keyData, algorithm) {
                return { _keyBytes: toUint8Array(keyData), algorithm: algorithm };
              },
              sign: async function(algorithm, key, data) {
                var hashName = (algorithm && algorithm.hash && (algorithm.hash.name || algorithm.hash)) ||
                  (key && key.algorithm && key.algorithm.hash && (key.algorithm.hash.name || key.algorithm.hash)) ||
                  'SHA-256';
                var javaMac = 'Hmac' + String(hashName).toUpperCase().replace(/[^A-Z0-9]/g, '');
                var hex = __omniHmacHex(javaMac, bytesToHex(toUint8Array(data)), bytesToHex(key._keyBytes || new Uint8Array(0)));
                return hexToBytes(hex).buffer;
              }
            }
          };

          // Cheerio shim backed by native Jsoup DOM registry with full DOM node properties (.attribs, .name, .tagName)
          function makeNodeRef(docId, nodeId) {
            var ref = { _docId: docId, _nodeId: nodeId, type: 'tag' };
            var cachedAttribs = null;
            var cachedTag = null;
            Object.defineProperty(ref, 'attribs', {
              enumerable: true,
              get: function() {
                if (cachedAttribs === null) {
                  try { cachedAttribs = JSON.parse(__omniCheerioAttribs(docId, nodeId)); } catch (_) { cachedAttribs = {}; }
                }
                return cachedAttribs;
              }
            });
            Object.defineProperty(ref, 'name', {
              enumerable: true,
              get: function() {
                if (cachedTag === null) cachedTag = __omniCheerioTagName(docId, nodeId);
                return cachedTag;
              }
            });
            Object.defineProperty(ref, 'tagName', {
              enumerable: true,
              get: function() {
                if (cachedTag === null) cachedTag = __omniCheerioTagName(docId, nodeId);
                return cachedTag;
              }
            });
            return ref;
          }

          function CheerioSelection(docId, nodeIds) {
            this._docId = docId;
            this._nodes = nodeIds || [];
            this.length = this._nodes.length;
            for (var i = 0; i < this._nodes.length; i++) {
              this[i] = makeNodeRef(docId, this._nodes[i]);
            }
          }
          CheerioSelection.prototype.find = function(selector) {
            var found = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var ids = JSON.parse(__omniCheerioSelect(this._docId, this._nodes[i], String(selector || '')));
              for (var j = 0; j < ids.length; j++) {
                if (!seen[ids[j]]) { seen[ids[j]] = true; found.push(ids[j]); }
              }
            }
            return new CheerioSelection(this._docId, found);
          };
          CheerioSelection.prototype.attr = function(name, value) {
            if (name === undefined) {
              if (this._nodes.length === 0) return undefined;
              try { return JSON.parse(__omniCheerioAttribs(this._docId, this._nodes[0])); } catch (_) { return {}; }
            }
            if (arguments.length >= 2) {
              for (var i = 0; i < this._nodes.length; i++) {
                __omniCheerioSetAttr(this._docId, this._nodes[i], String(name), value === null ? null : String(value));
              }
              return this;
            }
            if (this._nodes.length === 0) return undefined;
            var val = __omniCheerioAttr(this._docId, this._nodes[0], String(name || ''));
            return val === NULL_SENTINEL ? undefined : val;
          };
          CheerioSelection.prototype.prop = function(name) {
            var k = String(name || '').toLowerCase();
            if (k === 'tagname' || k === 'nodename') {
              return this._nodes.length > 0 ? __omniCheerioTagName(this._docId, this._nodes[0]).toUpperCase() : undefined;
            }
            return this.attr(name);
          };
          CheerioSelection.prototype.val = function() {
            return this.attr('value') || '';
          };
          CheerioSelection.prototype.data = function(name) {
            if (name === undefined) {
              var all = this.attr() || {};
              var out = {};
              var keys = Object.keys(all);
              for (var i = 0; i < keys.length; i++) {
                if (keys[i].indexOf('data-') === 0) {
                  var camel = keys[i].slice(5).replace(/-([a-z])/g, function(_, ch) { return ch.toUpperCase(); });
                  out[camel] = all[keys[i]];
                }
              }
              return out;
            }
            return this.attr('data-' + String(name || ''));
          };
          CheerioSelection.prototype.text = function() {
            var out = '';
            for (var i = 0; i < this._nodes.length; i++) {
              out += __omniCheerioText(this._docId, this._nodes[i]);
            }
            return out;
          };
          CheerioSelection.prototype.html = function() {
            if (this._nodes.length === 0) return null;
            return __omniCheerioHtml(this._docId, this._nodes[0]);
          };
          CheerioSelection.prototype.each = function(cb) {
            for (var i = 0; i < this._nodes.length; i++) {
              var elRef = makeNodeRef(this._docId, this._nodes[i]);
              if (cb.call(elRef, i, elRef) === false) break;
            }
            return this;
          };
          CheerioSelection.prototype.map = function(cb) {
            var res = [];
            for (var i = 0; i < this._nodes.length; i++) {
              var elRef = makeNodeRef(this._docId, this._nodes[i]);
              var v = cb.call(elRef, i, elRef);
              if (Array.isArray(v)) {
                for (var k = 0; k < v.length; k++) {
                  if (v[k] !== null && v[k] !== undefined) res.push(v[k]);
                }
              } else if (v !== null && v !== undefined) {
                res.push(v);
              }
            }
            var out = {
              length: res.length,
              get: function(idx) {
                if (idx === undefined) return res.slice();
                var n = idx < 0 ? res.length + idx : idx;
                return n >= 0 && n < res.length ? res[n] : undefined;
              },
              toArray: function() { return res.slice(); },
              each: function(fn) {
                for (var j = 0; j < res.length; j++) {
                  if (fn.call(res[j], j, res[j]) === false) break;
                }
                return out;
              },
              filter: function(fn) {
                return res.filter(function(item, j) { return fn.call(item, j, item); });
              }
            };
            for (var idx = 0; idx < res.length; idx++) out[idx] = res[idx];
            return out;
          };
          CheerioSelection.prototype.get = function(idx) {
            if (idx === undefined) {
              var self = this;
              return this._nodes.map(function(id) { return makeNodeRef(self._docId, id); });
            }
            var i = idx < 0 ? this._nodes.length + idx : idx;
            return i >= 0 && i < this._nodes.length ? makeNodeRef(this._docId, this._nodes[i]) : undefined;
          };
          CheerioSelection.prototype.toArray = function() { return this.get(); };
          CheerioSelection.prototype.first = function() {
            return new CheerioSelection(this._docId, this._nodes.length > 0 ? [this._nodes[0]] : []);
          };
          CheerioSelection.prototype.last = function() {
            return new CheerioSelection(this._docId, this._nodes.length > 0 ? [this._nodes[this._nodes.length - 1]] : []);
          };
          CheerioSelection.prototype.eq = function(idx) {
            var i = idx < 0 ? this._nodes.length + idx : idx;
            return new CheerioSelection(this._docId, i >= 0 && i < this._nodes.length ? [this._nodes[i]] : []);
          };
          CheerioSelection.prototype.slice = function(start, end) {
            return new CheerioSelection(this._docId, this._nodes.slice(start, end));
          };
          CheerioSelection.prototype.clone = function() {
            return new CheerioSelection(this._docId, this._nodes.slice());
          };
          CheerioSelection.prototype.children = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var kids = JSON.parse(__omniCheerioChildren(this._docId, this._nodes[i], selector ? String(selector) : ''));
              for (var j = 0; j < kids.length; j++) {
                if (!seen[kids[j]]) { seen[kids[j]] = true; out.push(kids[j]); }
              }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.contents = function() {
            return this.children();
          };
          CheerioSelection.prototype.parent = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var p = __omniCheerioParent(this._docId, this._nodes[i]);
              if (p > 0 && !seen[p]) {
                if (!selector || __omniCheerioIs(this._docId, p, String(selector))) {
                  seen[p] = true;
                  out.push(p);
                }
              }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.closest = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var c = __omniCheerioClosest(this._docId, this._nodes[i], String(selector || ''));
              if (c > 0 && !seen[c]) { seen[c] = true; out.push(c); }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.filter = function(selectorOrFn) {
            if (typeof selectorOrFn === 'function') {
              var kept = [];
              for (var i = 0; i < this._nodes.length; i++) {
                var elRef = makeNodeRef(this._docId, this._nodes[i]);
                if (selectorOrFn.call(elRef, i, elRef)) kept.push(this._nodes[i]);
              }
              return new CheerioSelection(this._docId, kept);
            }
            var ids = JSON.parse(__omniCheerioFilter(this._docId, JSON.stringify(this._nodes), String(selectorOrFn || '')));
            return new CheerioSelection(this._docId, ids);
          };
          CheerioSelection.prototype.not = function(selectorOrFn) {
            if (typeof selectorOrFn === 'function') {
              var kept = [];
              for (var i = 0; i < this._nodes.length; i++) {
                var elRef = makeNodeRef(this._docId, this._nodes[i]);
                if (!selectorOrFn.call(elRef, i, elRef)) kept.push(this._nodes[i]);
              }
              return new CheerioSelection(this._docId, kept);
            }
            var matched = JSON.parse(__omniCheerioFilter(this._docId, JSON.stringify(this._nodes), String(selectorOrFn || '')));
            var matchedSet = {};
            for (var j = 0; j < matched.length; j++) matchedSet[matched[j]] = true;
            return new CheerioSelection(this._docId, this._nodes.filter(function(id) { return !matchedSet[id]; }));
          };
          CheerioSelection.prototype.is = function(selectorOrFn) {
            if (typeof selectorOrFn === 'function') {
              for (var i = 0; i < this._nodes.length; i++) {
                var elRef = makeNodeRef(this._docId, this._nodes[i]);
                if (selectorOrFn.call(elRef, i, elRef)) return true;
              }
              return false;
            }
            var sel = String(selectorOrFn || '');
            for (var k = 0; k < this._nodes.length; k++) {
              if (__omniCheerioIs(this._docId, this._nodes[k], sel)) return true;
            }
            return false;
          };
          CheerioSelection.prototype.hasClass = function(cls) {
            for (var i = 0; i < this._nodes.length; i++) {
              if (__omniCheerioHasClass(this._docId, this._nodes[i], String(cls || ''))) return true;
            }
            return false;
          };
          CheerioSelection.prototype.next = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var n = __omniCheerioNext(this._docId, this._nodes[i]);
              if (n > 0 && !seen[n] && (!selector || __omniCheerioIs(this._docId, n, String(selector)))) {
                seen[n] = true;
                out.push(n);
              }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.prev = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var p = __omniCheerioPrev(this._docId, this._nodes[i]);
              if (p > 0 && !seen[p] && (!selector || __omniCheerioIs(this._docId, p, String(selector)))) {
                seen[p] = true;
                out.push(p);
              }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.siblings = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var ids = JSON.parse(__omniCheerioSiblings(this._docId, this._nodes[i], selector ? String(selector) : ''));
              for (var j = 0; j < ids.length; j++) {
                if (!seen[ids[j]]) { seen[ids[j]] = true; out.push(ids[j]); }
              }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.nextAll = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var ids = JSON.parse(__omniCheerioNextAll(this._docId, this._nodes[i], selector ? String(selector) : ''));
              for (var j = 0; j < ids.length; j++) {
                if (!seen[ids[j]]) { seen[ids[j]] = true; out.push(ids[j]); }
              }
            }
            return new CheerioSelection(this._docId, out);
          };
          CheerioSelection.prototype.prevAll = function(selector) {
            var out = [];
            var seen = {};
            for (var i = 0; i < this._nodes.length; i++) {
              var ids = JSON.parse(__omniCheerioPrevAll(this._docId, this._nodes[i], selector ? String(selector) : ''));
              for (var j = 0; j < ids.length; j++) {
                if (!seen[ids[j]]) { seen[ids[j]] = true; out.push(ids[j]); }
              }
            }
            return new CheerioSelection(this._docId, out);
          };

          var cheerioModule = {
            load: function(html) {
              var docId = __omniCheerioLoad(String(html || ''));
              function dollar(selector, context) {
                if (!selector) return new CheerioSelection(docId, []);
                if (selector instanceof CheerioSelection) return selector;
                if (typeof selector === 'object' && selector._nodeId) {
                  return new CheerioSelection(selector._docId || docId, [selector._nodeId]);
                }
                if (typeof selector === 'string') {
                  if (selector.trim().charAt(0) === '<') {
                    var fragDocId = __omniCheerioLoad(selector);
                    var fragIds = JSON.parse(__omniCheerioSelect(fragDocId, -1, 'body > *'));
                    return new CheerioSelection(fragDocId, fragIds);
                  }
                  if (typeof context === 'string') {
                    return dollar(context).find(selector);
                  }
                  var ctxId = -1;
                  if (context && context._nodeId) ctxId = context._nodeId;
                  else if (context instanceof CheerioSelection && context._nodes.length > 0) ctxId = context._nodes[0];
                  var ids = JSON.parse(__omniCheerioSelect(docId, ctxId, selector));
                  return new CheerioSelection(docId, ids);
                }
                return new CheerioSelection(docId, []);
              }
              dollar.html = function(el) {
                if (el && el._nodeId) return __omniCheerioHtml(docId, el._nodeId);
                return __omniCheerioHtml(docId, -1);
              };
              dollar.text = function(el) {
                if (el && el._nodeId) return __omniCheerioText(docId, el._nodeId);
                return __omniCheerioText(docId, -1);
              };
              dollar.root = function() {
                return new CheerioSelection(docId, [-1]);
              };
              dollar.parseHTML = function(str) {
                var fragDocId = __omniCheerioLoad(String(str || ''));
                var ids = JSON.parse(__omniCheerioSelect(fragDocId, -1, 'body > *'));
                return ids.map(function(id) { return makeNodeRef(fragDocId, id); });
              };
              return dollar;
            }
          };
          cheerioModule.default = cheerioModule;
          g.cheerio = cheerioModule;

          // Axios wrapper over fetch with redirect URL metadata, signal & timeout support
          async function axiosRequest(configOrUrl, maybeConfig) {
            var cfg = typeof configOrUrl === 'string'
              ? Object.assign({ url: configOrUrl }, maybeConfig || {})
              : Object.assign({}, configOrUrl || {});
            var url = cfg.url || '';
            if (cfg.baseURL && !/^https?:\/\//i.test(url)) {
              url = cfg.baseURL.replace(/\/+$/, '') + '/' + url.replace(/^\/+/, '');
            }
            if (cfg.params && typeof cfg.params === 'object') {
              var sp = new URLSearchParamsShim(cfg.params).toString();
              if (sp) url += (url.indexOf('?') >= 0 ? '&' : '?') + sp;
            }
            var headers = Object.assign({}, cfg.headers || {});
            var body = cfg.data;
            if (body !== undefined && body !== null && typeof body === 'object') {
              body = JSON.stringify(body);
              if (!headers['Content-Type'] && !headers['content-type']) {
                headers['Content-Type'] = 'application/json';
              }
            }
            var signal = cfg.signal || null;
            var timeoutTimer = null;
            if (!signal && typeof cfg.timeout === 'number' && cfg.timeout > 0) {
              var ac = new g.AbortController();
              signal = ac.signal;
              timeoutTimer = g.setTimeout(function() {
                var tErr = new Error('timeout of ' + cfg.timeout + 'ms exceeded');
                tErr.name = 'TimeoutError';
                ac.abort(tErr);
              }, cfg.timeout);
            }
            var resp;
            try {
              resp = await g.fetch(url, {
                method: (cfg.method || 'GET').toUpperCase(),
                headers: headers,
                body: body !== undefined && body !== null ? String(body) : null,
                redirect: cfg.maxRedirects === 0 ? 'manual' : 'follow',
                signal: signal
              });
            } finally {
              if (timeoutTimer !== null) g.clearTimeout(timeoutTimer);
            }
            var text = await resp.text();
            var data = text;
            if (cfg.responseType !== 'text') {
              var trimmed = text.trim();
              if ((trimmed.startsWith('{') && trimmed.endsWith('}')) || (trimmed.startsWith('[') && trimmed.endsWith(']'))) {
                try { data = JSON.parse(trimmed); } catch (e) {}
              }
            }
            var plainHeaders = resp.headers ? resp.headers._map : {};
            var finalUrl = resp.url || url;
            var result = {
              data: data,
              status: resp.status,
              statusText: resp.statusText,
              headers: plainHeaders,
              config: cfg,
              request: {
                responseURL: finalUrl,
                res: { responseUrl: finalUrl }
              }
            };
            if (!resp.ok && (!cfg.validateStatus || !cfg.validateStatus(resp.status))) {
              var err = new Error('Request failed with status code ' + resp.status);
              err.response = result;
              throw err;
            }
            return result;
          }
          function mergeAxiosConfig(defaults, overrides) {
            var d = defaults || {};
            var c = overrides || {};
            var merged = Object.assign({}, d, c);
            if (d.headers || c.headers) {
              merged.headers = Object.assign({}, d.headers || {}, c.headers || {});
            }
            return merged;
          }
          axiosRequest.get = function(url, cfg) { return axiosRequest(Object.assign({}, cfg || {}, { method: 'GET', url: url })); };
          axiosRequest.post = function(url, data, cfg) { return axiosRequest(Object.assign({}, cfg || {}, { method: 'POST', url: url, data: data })); };
          axiosRequest.put = function(url, data, cfg) { return axiosRequest(Object.assign({}, cfg || {}, { method: 'PUT', url: url, data: data })); };
          axiosRequest.patch = function(url, data, cfg) { return axiosRequest(Object.assign({}, cfg || {}, { method: 'PATCH', url: url, data: data })); };
          axiosRequest.delete = function(url, cfg) { return axiosRequest(Object.assign({}, cfg || {}, { method: 'DELETE', url: url })); };
          axiosRequest.head = function(url, cfg) { return axiosRequest(Object.assign({}, cfg || {}, { method: 'HEAD', url: url })); };
          axiosRequest.create = function(defaults) {
            var d = defaults || {};
            var inst = function(c, maybeCfg) {
              var extra = typeof c === 'string' ? Object.assign({ url: c }, maybeCfg || {}) : (c || {});
              return axiosRequest(mergeAxiosConfig(d, extra));
            };
            inst.get = function(u, c) { return axiosRequest(mergeAxiosConfig(d, Object.assign({}, c || {}, { method: 'GET', url: u }))); };
            inst.post = function(u, data, c) { return axiosRequest(mergeAxiosConfig(d, Object.assign({}, c || {}, { method: 'POST', url: u, data: data }))); };
            inst.put = function(u, data, c) { return axiosRequest(mergeAxiosConfig(d, Object.assign({}, c || {}, { method: 'PUT', url: u, data: data }))); };
            inst.patch = function(u, data, c) { return axiosRequest(mergeAxiosConfig(d, Object.assign({}, c || {}, { method: 'PATCH', url: u, data: data }))); };
            inst.delete = function(u, c) { return axiosRequest(mergeAxiosConfig(d, Object.assign({}, c || {}, { method: 'DELETE', url: u }))); };
            inst.head = function(u, c) { return axiosRequest(mergeAxiosConfig(d, Object.assign({}, c || {}, { method: 'HEAD', url: u }))); };
            inst.defaults = d;
            return inst;
          };
          axiosRequest.default = axiosRequest;
          g.axios = axiosRequest;

          // Complete CryptoJS shim backed by native javax.crypto / java.security
          function bytesToWords(u8) {
            var words = [];
            for (var i = 0; i < u8.length; i += 4) {
              words.push(
                ((u8[i] || 0) << 24) |
                ((u8[i + 1] || 0) << 16) |
                ((u8[i + 2] || 0) << 8) |
                (u8[i + 3] || 0)
              );
            }
            return words;
          }
          function wordsToBytes(words, sigBytes) {
            var n = typeof sigBytes === 'number' ? Math.max(0, sigBytes | 0) : ((words || []).length * 4);
            var out = new Uint8Array(n);
            for (var i = 0; i < n; i++) {
              var w = words[i >>> 2] || 0;
              out[i] = (w >>> (24 - (i % 4) * 8)) & 0xff;
            }
            return out;
          }
          function WordArrayShim(bytesOrWords, sigBytes) {
            if (bytesOrWords instanceof WordArrayShim) {
              this._u8 = new Uint8Array(bytesOrWords._u8);
            } else if (bytesOrWords instanceof Uint8Array) {
              this._u8 = new Uint8Array(bytesOrWords);
            } else if (Array.isArray(bytesOrWords)) {
              this._u8 = wordsToBytes(bytesOrWords, sigBytes);
            } else {
              this._u8 = utf8EncodeBytes(bytesOrWords || '');
            }
            this.sigBytes = this._u8.length;
            this.words = bytesToWords(this._u8);
          }
          WordArrayShim.create = function(words, sigBytes) {
            return new WordArrayShim(words || [], sigBytes);
          };
          WordArrayShim.random = function(nBytes) {
            return new WordArrayShim(hexToBytes(__omniRandomHex(Math.max(0, Number(nBytes) || 0))));
          };
          WordArrayShim.prototype.clone = function() {
            return new WordArrayShim(this._u8);
          };
          WordArrayShim.prototype.clamp = function() {
            if (this.sigBytes < this._u8.length) {
              this._u8 = this._u8.subarray(0, this.sigBytes);
              this.words = bytesToWords(this._u8);
            }
            return this;
          };
          WordArrayShim.prototype.concat = function(other) {
            var otherU8 = other instanceof WordArrayShim ? other._u8 : toUint8Array(other);
            var merged = new Uint8Array(this._u8.length + otherU8.length);
            merged.set(this._u8, 0);
            merged.set(otherU8, this._u8.length);
            this._u8 = merged;
            this.sigBytes = merged.length;
            this.words = bytesToWords(merged);
            return this;
          };
          WordArrayShim.prototype.toString = function(encoder) {
            if (!encoder || encoder === CryptoJSModule.enc.Hex) {
              return bytesToHex(this._u8);
            }
            if (encoder === CryptoJSModule.enc.Base64) {
              return bytesToBase64(this._u8);
            }
            if (encoder === CryptoJSModule.enc.Base64url) {
              return decodeBytesWith(this._u8, 'base64url');
            }
            if (encoder === CryptoJSModule.enc.Utf8) {
              return utf8DecodeBytes(this._u8);
            }
            if (encoder === CryptoJSModule.enc.Latin1) {
              return decodeBytesWith(this._u8, 'latin1');
            }
            if (typeof encoder === 'object' && typeof encoder.stringify === 'function') {
              return String(encoder.stringify(this));
            }
            return bytesToHex(this._u8);
          };

          function CipherParamsShim(opts) {
            var cfg = opts || {};
            this.ciphertext = cfg.ciphertext instanceof WordArrayShim ? cfg.ciphertext : new WordArrayShim(new Uint8Array(0));
            this.key = cfg.key instanceof WordArrayShim ? cfg.key : undefined;
            this.iv = cfg.iv instanceof WordArrayShim ? cfg.iv : undefined;
            this.salt = cfg.salt instanceof WordArrayShim ? cfg.salt : undefined;
            this._formattedB64 = cfg.formattedB64 || bytesToBase64(this.ciphertext._u8);
          }
          CipherParamsShim.prototype.toString = function(formatter) {
            if (formatter && typeof formatter.stringify === 'function') {
              return String(formatter.stringify(this));
            }
            return this._formattedB64;
          };

          function inputToWordArray(val) {
            if (val instanceof WordArrayShim) return val;
            if (val instanceof Uint8Array || val instanceof BufferShim) return new WordArrayShim(toUint8Array(val));
            return new WordArrayShim(utf8EncodeBytes(String(val === undefined || val === null ? '' : val)));
          }

          var CryptoJSModule = {
            lib: {
              WordArray: WordArrayShim,
              CipherParams: {
                create: function(cfg) { return new CipherParamsShim(cfg); }
              }
            },
            enc: {
              Utf8: {
                parse: function(s) { return new WordArrayShim(utf8EncodeBytes(s)); },
                stringify: function(wa) { return wa instanceof WordArrayShim ? wa.toString(CryptoJSModule.enc.Utf8) : String(wa || ''); }
              },
              Latin1: {
                parse: function(s) { return new WordArrayShim(encodeTextWith(s, 'latin1')); },
                stringify: function(wa) { return wa instanceof WordArrayShim ? wa.toString(CryptoJSModule.enc.Latin1) : String(wa || ''); }
              },
              Base64: {
                parse: function(s) { return new WordArrayShim(base64ToBytes(s)); },
                stringify: function(wa) { return wa instanceof WordArrayShim ? wa.toString(CryptoJSModule.enc.Base64) : __omniB64Enc(String(wa || '')); }
              },
              Base64url: {
                parse: function(s) { return new WordArrayShim(base64ToBytes(s)); },
                stringify: function(wa) { return wa instanceof WordArrayShim ? wa.toString(CryptoJSModule.enc.Base64url) : ''; }
              },
              Hex: {
                parse: function(s) { return new WordArrayShim(hexToBytes(s)); },
                stringify: function(wa) { return wa instanceof WordArrayShim ? wa.toString(CryptoJSModule.enc.Hex) : bytesToHex(utf8EncodeBytes(String(wa || ''))); }
              }
            },
            mode: { CBC: 'CBC', ECB: 'ECB' },
            pad: { Pkcs7: 'PKCS5Padding', PKCS7: 'PKCS5Padding', NoPadding: 'NoPadding', ZeroPadding: 'NoPadding' },
            format: {
              OpenSSL: {
                stringify: function(cp) { return cp ? cp.toString() : ''; },
                parse: function(str) { return new CipherParamsShim({ ciphertext: new WordArrayShim(base64ToBytes(str)), formattedB64: String(str || '') }); }
              }
            },
            MD5: function(s) {
              var wa = inputToWordArray(s);
              return new WordArrayShim(hexToBytes(__omniHashBytesHex('MD5', bytesToHex(wa._u8))));
            },
            SHA1: function(s) {
              var wa = inputToWordArray(s);
              return new WordArrayShim(hexToBytes(__omniHashBytesHex('SHA-1', bytesToHex(wa._u8))));
            },
            SHA256: function(s) {
              var wa = inputToWordArray(s);
              return new WordArrayShim(hexToBytes(__omniHashBytesHex('SHA-256', bytesToHex(wa._u8))));
            },
            SHA512: function(s) {
              var wa = inputToWordArray(s);
              return new WordArrayShim(hexToBytes(__omniHashBytesHex('SHA-512', bytesToHex(wa._u8))));
            },
            HmacMD5: function(msg, key) {
              var m = inputToWordArray(msg);
              var k = inputToWordArray(key);
              return new WordArrayShim(hexToBytes(__omniHmacHex('HmacMD5', bytesToHex(m._u8), bytesToHex(k._u8))));
            },
            HmacSHA1: function(msg, key) {
              var m = inputToWordArray(msg);
              var k = inputToWordArray(key);
              return new WordArrayShim(hexToBytes(__omniHmacHex('HmacSHA1', bytesToHex(m._u8), bytesToHex(k._u8))));
            },
            HmacSHA256: function(msg, key) {
              var m = inputToWordArray(msg);
              var k = inputToWordArray(key);
              return new WordArrayShim(hexToBytes(__omniHmacHex('HmacSHA256', bytesToHex(m._u8), bytesToHex(k._u8))));
            },
            HmacSHA512: function(msg, key) {
              var m = inputToWordArray(msg);
              var k = inputToWordArray(key);
              return new WordArrayShim(hexToBytes(__omniHmacHex('HmacSHA512', bytesToHex(m._u8), bytesToHex(k._u8))));
            },
            AES: {
              decrypt: function(cipher, key, cfg) {
                var ct;
                if (cipher && typeof cipher === 'object' && cipher.ciphertext) {
                  ct = (cipher.salt && cipher._formattedB64)
                    ? cipher._formattedB64
                    : cipher.ciphertext.toString(CryptoJSModule.enc.Base64);
                } else {
                  ct = String(cipher || '');
                }
                var isRaw = key instanceof WordArrayShim;
                var keyStr = isRaw ? key.toString(CryptoJSModule.enc.Hex) : String(key || '');
                var ivHex = cfg && cfg.iv ? (cfg.iv instanceof WordArrayShim ? cfg.iv.toString(CryptoJSModule.enc.Hex) : bytesToHex(utf8EncodeBytes(String(cfg.iv)))) : '';
                var mode = (cfg && cfg.mode) ? String(cfg.mode) : 'CBC';
                var pad = (cfg && cfg.padding) ? String(cfg.padding) : 'PKCS5Padding';
                var plain = __omniAesDecrypt(ct, keyStr, isRaw, ivHex, mode, pad);
                return new WordArrayShim(utf8EncodeBytes(plain));
              },
              encrypt: function(plain, key, cfg) {
                var pt = plain instanceof WordArrayShim ? plain.toString(CryptoJSModule.enc.Utf8) : String(plain || '');
                var isRaw = key instanceof WordArrayShim;
                var keyStr = isRaw ? key.toString(CryptoJSModule.enc.Hex) : String(key || '');
                var ivHex = cfg && cfg.iv ? (cfg.iv instanceof WordArrayShim ? cfg.iv.toString(CryptoJSModule.enc.Hex) : bytesToHex(utf8EncodeBytes(String(cfg.iv)))) : '';
                var mode = (cfg && cfg.mode) ? String(cfg.mode) : 'CBC';
                var pad = (cfg && cfg.padding) ? String(cfg.padding) : 'PKCS5Padding';
                var b64 = __omniAesEncrypt(pt, keyStr, isRaw, ivHex, mode, pad);
                var rawBytes = b64 ? base64ToBytes(b64) : new Uint8Array(0);
                var saltWa = undefined;
                var cipherBytes = rawBytes;
                if (!isRaw && !ivHex && rawBytes.length > 16) {
                  var prefix = decodeBytesWith(rawBytes.subarray(0, 8), 'latin1');
                  if (prefix === 'Salted__') {
                    saltWa = new WordArrayShim(rawBytes.subarray(8, 16));
                    cipherBytes = rawBytes.subarray(16);
                  }
                }
                return new CipherParamsShim({
                  ciphertext: new WordArrayShim(cipherBytes),
                  key: isRaw ? key : undefined,
                  iv: cfg && cfg.iv instanceof WordArrayShim ? cfg.iv : undefined,
                  salt: saltWa,
                  formattedB64: b64
                });
              }
            }
          };
          CryptoJSModule.default = CryptoJSModule;
          g.CryptoJS = CryptoJSModule;

          // CommonJS require(...) shim for Nuvio plugins
          g.require = function(modName) {
            var name = String(modName || '').trim().toLowerCase();
            if (name === 'cheerio' || name === 'cheerio-without-node-native') return cheerioModule;
            if (name === 'axios') return axiosRequest;
            if (name === 'crypto-js' || name.indexOf('crypto-js/') === 0) return CryptoJSModule;
            if (name === 'crypto') return g.crypto;
            if (name === 'url') return { URL: URLShim, URLSearchParams: URLSearchParamsShim };
            if (name === 'buffer') return { Buffer: BufferShim };
            if (name === 'util') return { TextEncoder: g.TextEncoder, TextDecoder: g.TextDecoder };
            if (name === 'querystring') {
              return {
                stringify: function(o) { return new URLSearchParamsShim(o).toString(); },
                parse: function(s) {
                  var sp = new URLSearchParamsShim(s);
                  var res = {};
                  for (var i = 0; i < sp._entries.length; i++) res[sp._entries[i][0]] = sp._entries[i][1];
                  return res;
                }
              };
            }
            return {};
          };
          return 'ok';
        })(globalThis);
    """.trimIndent()
}
