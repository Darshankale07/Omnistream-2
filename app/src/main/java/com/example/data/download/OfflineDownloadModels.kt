package com.example.data.download

import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.squareup.moshi.JsonClass

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    ;

    val isActive: Boolean
        get() = this == QUEUED || this == DOWNLOADING

    companion object {
        fun fromNameOrDefault(raw: String?): DownloadStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: QUEUED
    }
}

enum class DownloadMediaType {
    MOVIE,
    SERIES,
    ANIME,
    ;

    companion object {
        fun fromNameOrDefault(raw: String?): DownloadMediaType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MOVIE
    }
}

@JsonClass(generateAdapter = false)
data class DownloadedSubtitleTrack(
    val label: String,
    val localPath: String,
    val mimeType: String = "text/vtt",
    val language: String? = null,
)

@JsonClass(generateAdapter = false)
data class DownloadCustomHeadersDto(
    val headers: Map<String, String> = emptyMap(),
)

/**
 * Pure value representation of a Media3 [androidx.media3.common.StreamKey] for selecting
 * specific HLS/DASH adaptive video or audio renditions during offline download.
 */
data class DownloadStreamKeySpec(
    val periodIndex: Int,
    val groupIndex: Int,
    val streamIndex: Int,
)

data class OfflineDownloadItem(
    val downloadId: String,
    val mediaId: String,
    val mediaType: DownloadMediaType,
    val mediaSource: MediaSource,
    val title: String,
    val seriesTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeId: String? = null,
    val posterUrl: String? = null,
    val localPosterPath: String? = null,
    val streamUrl: String,
    val mimeType: String,
    val qualityLabel: String,
    val audioLanguage: String,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val customHeaders: Map<String, String> = emptyMap(),
    val localSubtitles: List<DownloadedSubtitleTrack> = emptyList(),
    val standaloneAudioUrl: String? = null,
    val localAudioPath: String? = null,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val audioDownloadedBytes: Long = 0L,
    val audioTotalBytes: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val createdAt: Long = 0L,
) {
    /** Combined video + standalone audio downloaded bytes for unified UI progress. */
    val effectiveBytesDownloaded: Long
        get() = (bytesDownloaded.coerceAtLeast(0L) + audioDownloadedBytes.coerceAtLeast(0L))

    /** Combined video + standalone audio total bytes when known. */
    val effectiveTotalBytes: Long
        get() = (totalBytes.coerceAtLeast(0L) + audioTotalBytes.coerceAtLeast(0L))

    val progressFraction: Float
        get() = when {
            status == DownloadStatus.COMPLETED -> 1f
            effectiveTotalBytes > 0L -> (effectiveBytesDownloaded.toFloat() / effectiveTotalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    /** Prefers locally saved poster file so artwork loads 100% offline in Airplane Mode. */
    val effectivePosterModel: String?
        get() = localPosterPath?.takeIf { it.isNotBlank() } ?: posterUrl

    /** Effective show grouping key/name for TV Series & Anime. */
    val effectiveSeriesTitle: String
        get() = seriesTitle?.takeIf { it.isNotBlank() }
            ?: title.substringBefore(" — ").trim().ifBlank { title }

    val episodeBadge: String?
        get() = when {
            mediaType == DownloadMediaType.ANIME && episode != null -> "EP $episode"
            season != null && episode != null -> "S${season}E${episode}"
            else -> null
        }

    fun effectiveHeadersMap(): Map<String, String> =
        LinkedHashMap<String, String>().apply {
            putAll(headers.toRequestProperties())
            putAll(customHeaders)
        }

    fun toExternalSubtitles(): List<ExternalSubtitleTrack> = localSubtitles.map { sub ->
        ExternalSubtitleTrack(
            label = sub.label,
            url = if (sub.localPath.startsWith("file://")) sub.localPath else "file://${sub.localPath}",
            mimeType = sub.mimeType,
            language = sub.language,
        )
    }

    fun effectiveLocalAudioUri(): String? = localAudioPath?.takeIf { it.isNotBlank() }?.let { path ->
        if (path.startsWith("file://")) path else "file://$path"
    }
}

data class DownloadQualityChoice(
    val id: String,
    val label: String,
    val streamUrl: String,
    val mimeType: String,
    val estimatedBytes: Long? = null,
    val isDataSaver: Boolean = false,
    val resolutionHeight: Int? = null,
    val streamKeys: List<DownloadStreamKeySpec> = emptyList(),
)

data class DownloadAudioChoice(
    val id: String,
    val label: String,
    val languageCode: String? = null,
    val streamUrl: String? = null,
    val mimeType: String? = null,
    val headers: AnimeStreamHeaders? = null,
    val standaloneAudioUrl: String? = null,
    val streamKeys: List<DownloadStreamKeySpec> = emptyList(),
    val isHindi: Boolean = false,
)

data class DownloadPickerOptions(
    val mediaId: String,
    val mediaType: DownloadMediaType,
    val mediaSource: MediaSource,
    val title: String,
    val seriesTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeId: String? = null,
    val posterUrl: String? = null,
    val qualities: List<DownloadQualityChoice>,
    val audioChoices: List<DownloadAudioChoice>,
    val defaultHeaders: AnimeStreamHeaders = AnimeStreamHeaders(),
    val customHeaders: Map<String, String> = emptyMap(),
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
)

data class DownloadRequestSpec(
    val mediaId: String,
    val mediaType: DownloadMediaType,
    val mediaSource: MediaSource,
    val title: String,
    val seriesTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeId: String? = null,
    val posterUrl: String? = null,
    val streamUrl: String,
    val mimeType: String,
    val qualityLabel: String,
    val audioLanguage: String,
    val estimatedBytes: Long = 0L,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val customHeaders: Map<String, String> = emptyMap(),
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
    val standaloneAudioUrl: String? = null,
    val streamKeys: List<DownloadStreamKeySpec> = emptyList(),
) {
    fun effectiveHeadersMap(): Map<String, String> =
        LinkedHashMap<String, String>().apply {
            putAll(headers.toRequestProperties())
            putAll(customHeaders)
        }

    fun buildDownloadId(): String = buildDownloadId(
        mediaType = mediaType,
        mediaId = mediaId,
        season = season,
        episode = episode,
        episodeId = episodeId,
        audioLanguage = audioLanguage,
    )

    companion object {
        fun buildDownloadId(
            mediaType: DownloadMediaType,
            mediaId: String,
            season: Int?,
            episode: Int?,
            episodeId: String?,
            audioLanguage: String,
        ): String {
            val langSlug = audioLanguage.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").ifBlank { "default" }
            val epPart = when {
                mediaType == DownloadMediaType.ANIME -> "ep_${episode ?: 1}_${episodeId.orEmpty().hashCode()}"
                season != null && episode != null -> "s${season}_e${episode}"
                else -> "main"
            }
            return "dl_${mediaType.name.lowercase()}_${mediaId.trim()}_${epPart}_$langSlug"
        }
    }
}

data class RefreshedDownloadStream(
    val streamUrl: String,
    val mimeType: String,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val customHeaders: Map<String, String> = headers.sanitized().toRequestProperties(),
    val standaloneAudioUrl: String? = null,
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
)

sealed interface DownloadResumeResult {
    data object Resumed : DownloadResumeResult
    data object AlreadyCompleted : DownloadResumeResult
    data object NotFound : DownloadResumeResult
    data class Failed(val message: String) : DownloadResumeResult
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(java.util.Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(java.util.Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
