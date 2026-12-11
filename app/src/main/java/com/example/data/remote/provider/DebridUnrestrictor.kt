package com.example.data.remote.provider

import com.example.core.AppLogger
import com.example.core.DebridServiceType
import com.example.core.UrlSecurity
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

data class DebridDirectStream(
    val url: String,
    val mimeType: String,
    val service: DebridServiceType,
    val fileSizeBytes: Long? = null,
    val filename: String? = null,
)

/**
 * Unrestricts torrent `infoHash` or `magnet:?xt=...` entries returned by Stremio addons into
 * direct, high-speed HTTPS streams using user-configured AES-256-GCM encrypted tokens for
 * Real-Debrid, TorBox, or AllDebrid.
 *
 * Security:
 * - Never logs raw tokens or Authorization headers.
 * - Strictly validates all returned stream URLs as HTTPS via [UrlSecurity.sanitizeHttpsUrlOrNull].
 */
class DebridUnrestrictor(
    private val httpClient: OkHttpClient,
    private val moshi: Moshi,
    private val tokenProvider: suspend (DebridServiceType) -> String?,
) {
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    )

    suspend fun hasAnyToken(): Boolean = DebridServiceType.entries.any { service ->
        !tokenProvider(service).isNullOrBlank()
    }

    suspend fun unrestrictInfoHashOrMagnet(
        infoHash: String? = null,
        magnetUri: String? = null,
        fileIndex: Int? = null,
    ): DebridDirectStream? = withContext(Dispatchers.IO) {
        val normalizedHash = extractInfoHash(infoHash, magnetUri) ?: return@withContext null
        val normalizedMagnet = magnetUri?.trim()
            ?.takeIf { it.startsWith("magnet:?", ignoreCase = true) }
            ?: "magnet:?xt=urn:btih:$normalizedHash"

        for (service in DebridServiceType.entries) {
            val token = tokenProvider(service)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val resolved = when (service) {
                DebridServiceType.REAL_DEBRID -> unrestrictViaRealDebrid(token, normalizedMagnet, fileIndex)
                DebridServiceType.TORBOX -> unrestrictViaTorBox(token, normalizedMagnet, fileIndex)
                DebridServiceType.ALLDEBRID -> unrestrictViaAllDebrid(token, normalizedMagnet)
            }
            if (resolved != null) {
                return@withContext resolved
            }
        }
        null
    }

    private fun unrestrictViaRealDebrid(
        token: String,
        magnetUri: String,
        fileIndex: Int?,
    ): DebridDirectStream? {
        return runCatching {
            // 1. Add magnet
            val addReq = Request.Builder()
                .url("$REAL_DEBRID_API/torrents/addMagnet")
                .header("Authorization", "Bearer $token")
                .post(FormBody.Builder().add("magnet", magnetUri).build())
                .build()
            val addJson = executeJsonMap(addReq) ?: return@runCatching null
            val torrentId = (addJson["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@runCatching null

            // 2. Select file (specific index or all)
            val selectFilesParam = fileIndex?.takeIf { it >= 0 }?.let { (it + 1).toString() } ?: "all"
            val selectReq = Request.Builder()
                .url("$REAL_DEBRID_API/torrents/selectFiles/$torrentId")
                .header("Authorization", "Bearer $token")
                .post(FormBody.Builder().add("files", selectFilesParam).build())
                .build()
            httpClient.newCall(selectReq).execute().close()

            // 3. Query torrent info for ready links
            val infoReq = Request.Builder()
                .url("$REAL_DEBRID_API/torrents/info/$torrentId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val infoJson = executeJsonMap(infoReq) ?: return@runCatching null
            val links = (infoJson["links"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it) }
                .orEmpty()
            val targetLink = links.firstOrNull() ?: return@runCatching null

            // 4. Unrestrict link -> direct HTTPS stream
            val unrestrictReq = Request.Builder()
                .url("$REAL_DEBRID_API/unrestrict/link")
                .header("Authorization", "Bearer $token")
                .post(FormBody.Builder().add("link", targetLink).build())
                .build()
            val unrestrictJson = executeJsonMap(unrestrictReq) ?: return@runCatching null
            val directUrl = UrlSecurity.sanitizeHttpsUrlOrNull(unrestrictJson["download"] as? String)
                ?: return@runCatching null
            val filename = (unrestrictJson["filename"] as? String)?.trim()
            val sizeBytes = (unrestrictJson["filesize"] as? Number)?.toLong()?.takeIf { it > 0L }

            DebridDirectStream(
                url = directUrl,
                mimeType = detectVideoMimeType(directUrl, filename),
                service = DebridServiceType.REAL_DEBRID,
                fileSizeBytes = sizeBytes,
                filename = filename,
            )
        }.onFailure { err ->
            AppLogger.w("DebridUnrestrictor", "Real-Debrid unrestrict failed", err)
        }.getOrNull()
    }

    private fun unrestrictViaTorBox(
        token: String,
        magnetUri: String,
        fileIndex: Int?,
    ): DebridDirectStream? {
        return runCatching {
            val createReq = Request.Builder()
                .url("$TORBOX_API/torrents/createtorrent")
                .header("Authorization", "Bearer $token")
                .post(FormBody.Builder().add("magnet", magnetUri).build())
                .build()
            val createJson = executeJsonMap(createReq) ?: return@runCatching null
            val dataObj = createJson["data"] as? Map<*, *>
            val torrentId = (dataObj?.get("torrent_id") as? Number)?.toLong() ?: return@runCatching null

            val listReq = Request.Builder()
                .url("$TORBOX_API/torrents/mylist?id=$torrentId&bypass_cache=true")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val listJson = executeJsonMap(listReq) ?: return@runCatching null
            val torrentObj = listJson["data"] as? Map<*, *>
            val files = (torrentObj?.get("files") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            val bestFile = if (fileIndex != null && fileIndex in files.indices) {
                files[fileIndex]
            } else {
                files.maxByOrNull { (it["size"] as? Number)?.toLong() ?: 0L }
            }
            val fileId = (bestFile?.get("id") as? Number)?.toLong() ?: 0L
            val filename = (bestFile?.get("short_name") as? String ?: bestFile?.get("name") as? String)?.trim()
            val sizeBytes = (bestFile?.get("size") as? Number)?.toLong()?.takeIf { it > 0L }

            val dlReq = Request.Builder()
                .url("$TORBOX_API/torrents/requestdl?token=${URLEncoder.encode(token, "UTF-8")}&torrent_id=$torrentId&file_id=$fileId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val dlJson = executeJsonMap(dlReq) ?: return@runCatching null
            val directUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dlJson["data"] as? String)
                ?: return@runCatching null

            DebridDirectStream(
                url = directUrl,
                mimeType = detectVideoMimeType(directUrl, filename),
                service = DebridServiceType.TORBOX,
                fileSizeBytes = sizeBytes,
                filename = filename,
            )
        }.onFailure { err ->
            AppLogger.w("DebridUnrestrictor", "TorBox unrestrict failed", err)
        }.getOrNull()
    }

    private fun unrestrictViaAllDebrid(
        token: String,
        magnetUri: String,
    ): DebridDirectStream? {
        return runCatching {
            val uploadReq = Request.Builder()
                .url("$ALLDEBRID_API/magnet/upload?agent=OmniStream")
                .header("Authorization", "Bearer $token")
                .post(FormBody.Builder().add("magnets[]", magnetUri).build())
                .build()
            val uploadJson = executeJsonMap(uploadReq) ?: return@runCatching null
            val dataObj = uploadJson["data"] as? Map<*, *>
            val magnets = (dataObj?.get("magnets") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            val magnetId = (magnets.firstOrNull()?.get("id") as? Number)?.toLong() ?: return@runCatching null

            val statusReq = Request.Builder()
                .url("$ALLDEBRID_API/magnet/status?agent=OmniStream&id=$magnetId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val statusJson = executeJsonMap(statusReq) ?: return@runCatching null
            val statusData = statusJson["data"] as? Map<*, *>
            val magnetStatus = statusData?.get("magnets") as? Map<*, *>
            val links = (magnetStatus?.get("links") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            val largestLink = links.maxByOrNull { (it["size"] as? Number)?.toLong() ?: 0L }
            val lockedLink = UrlSecurity.sanitizeHttpsUrlOrNull(largestLink?.get("link") as? String)
                ?: return@runCatching null

            val unlockReq = Request.Builder()
                .url("$ALLDEBRID_API/link/unlock?agent=OmniStream&link=${URLEncoder.encode(lockedLink, "UTF-8")}")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val unlockJson = executeJsonMap(unlockReq) ?: return@runCatching null
            val unlockData = unlockJson["data"] as? Map<*, *>
            val directUrl = UrlSecurity.sanitizeHttpsUrlOrNull(unlockData?.get("link") as? String)
                ?: return@runCatching null
            val filename = (unlockData?.get("filename") as? String)?.trim()
            val sizeBytes = (unlockData?.get("filesize") as? Number)?.toLong()?.takeIf { it > 0L }

            DebridDirectStream(
                url = directUrl,
                mimeType = detectVideoMimeType(directUrl, filename),
                service = DebridServiceType.ALLDEBRID,
                fileSizeBytes = sizeBytes,
                filename = filename,
            )
        }.onFailure { err ->
            AppLogger.w("DebridUnrestrictor", "AllDebrid unrestrict failed", err)
        }.getOrNull()
    }

    private fun executeJsonMap(request: Request): Map<String, Any?>? {
        return httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
            runCatching { mapAdapter.fromJson(body) }.getOrNull()
        }
    }

    companion object {
        private const val REAL_DEBRID_API = "https://api.real-debrid.com/rest/1.0"
        private const val TORBOX_API = "https://api.torbox.app/v1/api"
        private const val ALLDEBRID_API = "https://api.alldebrid.com/v4"

        private val INFO_HASH_REGEX = Regex("^[a-fA-F0-9]{40}$")
        private val MAGNET_BTIH_REGEX = Regex("""xt=urn:btih:([a-fA-F0-9]{40})""", RegexOption.IGNORE_CASE)

        fun extractInfoHash(infoHash: String?, magnetUri: String?): String? {
            val cleanDirect = infoHash?.trim()?.takeIf { INFO_HASH_REGEX.matches(it) }
            if (cleanDirect != null) return cleanDirect.lowercase(Locale.US)
            val fromMagnet = magnetUri?.let { MAGNET_BTIH_REGEX.find(it)?.groupValues?.getOrNull(1) }
            return fromMagnet?.lowercase(Locale.US)
        }

        fun detectVideoMimeType(url: String, filename: String? = null): String {
            val probe = "${url.lowercase(Locale.US)} ${filename.orEmpty().lowercase(Locale.US)}"
            return when {
                probe.contains(".m3u8") -> "application/x-mpegURL"
                probe.contains(".mpd") -> "application/dash+xml"
                probe.contains(".mkv") -> "video/x-matroska"
                else -> "video/mp4"
            }
        }
    }
}
