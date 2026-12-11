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

data class OfflineDownloadItem(
    val downloadId: String,
    val mediaId: String,
    val mediaType: DownloadMediaType,
    val mediaSource: MediaSource,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeId: String? = null,
    val posterUrl: String? = null,
    val streamUrl: String,
    val mimeType: String,
    val qualityLabel: String,
    val audioLanguage: String,
    val headers: AnimeStreamHeaders = AnimeStreamHeaders(),
    val localSubtitles: List<DownloadedSubtitleTrack> = emptyList(),
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val createdAt: Long = 0L,
) {
    val progressFraction: Float
        get() = when {
            status == DownloadStatus.COMPLETED -> 1f
            totalBytes > 0L -> (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val episodeBadge: String?
        get() = when {
            mediaType == DownloadMediaType.ANIME && episode != null -> "EP $episode"
            season != null && episode != null -> "S${season}E${episode}"
            else -> null
        }

    fun toExternalSubtitles(): List<ExternalSubtitleTrack> = localSubtitles.map { sub ->
        ExternalSubtitleTrack(
            label = sub.label,
            url = if (sub.localPath.startsWith("file://")) sub.localPath else "file://${sub.localPath}",
            mimeType = sub.mimeType,
            language = sub.language,
        )
    }
}

data class DownloadQualityChoice(
    val id: String,
    val label: String,
    val streamUrl: String,
    val mimeType: String,
    val estimatedBytes: Long? = null,
    val isDataSaver: Boolean = false,
)

data class DownloadAudioChoice(
    val id: String,
    val label: String,
    val languageCode: String? = null,
    val streamUrl: String? = null,
    val mimeType: String? = null,
    val headers: AnimeStreamHeaders? = null,
)

data class DownloadPickerOptions(
    val mediaId: String,
    val mediaType: DownloadMediaType,
    val mediaSource: MediaSource,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeId: String? = null,
    val posterUrl: String? = null,
    val qualities: List<DownloadQualityChoice>,
    val audioChoices: List<DownloadAudioChoice>,
    val defaultHeaders: AnimeStreamHeaders = AnimeStreamHeaders(),
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
)

data class DownloadRequestSpec(
    val mediaId: String,
    val mediaType: DownloadMediaType,
    val mediaSource: MediaSource,
    val title: String,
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
    val subtitles: List<ExternalSubtitleTrack> = emptyList(),
) {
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
