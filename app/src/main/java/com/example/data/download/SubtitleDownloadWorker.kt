package com.example.data.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.example.OmniStreamApp
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

@JsonClass(generateAdapter = false)
data class PendingSubtitleDownloadDto(
    val label: String,
    val url: String,
    val mimeType: String = "text/vtt",
    val language: String? = null,
)

/**
 * WorkManager worker that downloads matching HTTPS .vtt / .srt subtitle tracks locally
 * into app-private storage (filesDir/offline_subtitles/{downloadId}/) so offline playback
 * renders subtitles seamlessly even in Airplane Mode.
 */
class SubtitleDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getString(KEY_DOWNLOAD_ID)?.trim().orEmpty()
        val subtitlesJson = inputData.getString(KEY_SUBTITLES_JSON).orEmpty()
        if (downloadId.isEmpty() || subtitlesJson.isBlank()) {
            return@withContext Result.success()
        }

        val app = applicationContext as? OmniStreamApp ?: return@withContext Result.success()
        val container = app.container
        val moshi = container.networkModule.moshi
        val httpClient = container.networkModule.streamingHttpClient
        val dao = container.database.offlineDownloadDao()

        val pendingType = Types.newParameterizedType(List::class.java, PendingSubtitleDownloadDto::class.java)
        val pendingAdapter = moshi.adapter<List<PendingSubtitleDownloadDto>>(pendingType)
        val pendingList = runCatching { pendingAdapter.fromJson(subtitlesJson).orEmpty() }.getOrDefault(emptyList())
        if (pendingList.isEmpty()) {
            return@withContext Result.success()
        }

        val headers = AnimeStreamHeaders(
            referer = inputData.getString(KEY_HEADER_REFERER),
            origin = inputData.getString(KEY_HEADER_ORIGIN),
            userAgent = inputData.getString(KEY_HEADER_USER_AGENT),
            cookie = inputData.getString(KEY_HEADER_COOKIE),
        ).sanitized()
        val headerProps = AnimeHttpDataSourceBuilder.buildRequestHeaders(headers)

        val safeFolderName = downloadId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val targetDir = File(AnimeHttpDataSourceBuilder.trustedSubtitlesDir(applicationContext), safeFolderName)
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }

        val downloaded = mutableListOf<DownloadedSubtitleTrack>()
        pendingList.forEachIndexed { index, sub ->
            val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(sub.url) ?: return@forEachIndexed
            val lowerUrl = safeUrl.lowercase()
            val (ext, normalizedMime) = when {
                sub.mimeType.equals("text/x-ssa", ignoreCase = true) ||
                    lowerUrl.contains(".ass") ||
                    lowerUrl.contains(".ssa") ->
                    (if (lowerUrl.contains(".ssa")) "ssa" else "ass") to "text/x-ssa"
                sub.mimeType.equals("application/x-subrip", ignoreCase = true) ||
                    lowerUrl.contains(".srt") ->
                    "srt" to "application/x-subrip"
                else ->
                    "vtt" to "text/vtt"
            }
            val safeLang = (sub.language ?: "sub").replace(Regex("[^a-zA-Z0-9_-]"), "").ifBlank { "sub" }
            val outFile = File(targetDir, "track_${index}_$safeLang.$ext")

            val reqBuilder = Request.Builder().url(safeUrl).get()
            headerProps.forEach { (k, v) -> reqBuilder.header(k, v) }

            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    if (bytes.isEmpty() || bytes.size > MAX_SUBTITLE_BYTES) return@use
                    outFile.writeBytes(bytes)
                    downloaded += DownloadedSubtitleTrack(
                        label = sub.label,
                        localPath = outFile.canonicalPath,
                        mimeType = normalizedMime,
                        language = sub.language,
                    )
                }
            }.onFailure { err ->
                AppLogger.w("SubtitleDownloadWorker", "Failed downloading subtitle ${sub.label}", err)
            }
        }

        if (downloaded.isNotEmpty()) {
            val savedType = Types.newParameterizedType(List::class.java, DownloadedSubtitleTrack::class.java)
            val savedAdapter = moshi.adapter<List<DownloadedSubtitleTrack>>(savedType)
            dao.updateLocalSubtitles(downloadId, savedAdapter.toJson(downloaded))
        }

        Result.success()
    }

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val KEY_SUBTITLES_JSON = "subtitles_json"
        const val KEY_HEADER_REFERER = "header_referer"
        const val KEY_HEADER_ORIGIN = "header_origin"
        const val KEY_HEADER_USER_AGENT = "header_user_agent"
        const val KEY_HEADER_COOKIE = "header_cookie"
        private const val MAX_SUBTITLE_BYTES = 10 * 1024 * 1024 // 10 MB safety cap

        fun buildInputData(
            downloadId: String,
            subtitlesJson: String,
            headers: AnimeStreamHeaders,
        ): Data {
            val sanitized = headers.sanitized()
            return Data.Builder()
                .putString(KEY_DOWNLOAD_ID, downloadId)
                .putString(KEY_SUBTITLES_JSON, subtitlesJson)
                .putString(KEY_HEADER_REFERER, sanitized.referer)
                .putString(KEY_HEADER_ORIGIN, sanitized.origin)
                .putString(KEY_HEADER_USER_AGENT, sanitized.userAgent)
                .putString(KEY_HEADER_COOKIE, sanitized.cookie)
                .build()
        }
    }
}
