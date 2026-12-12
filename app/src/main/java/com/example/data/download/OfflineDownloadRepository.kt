package com.example.data.download

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.data.local.dao.OfflineDownloadDao
import com.example.data.local.entity.OfflineDownloadEntity
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.ResolvedPlayback
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Repository coordinating offline downloads in Room and Media3 [OmniDownloadEngine].
 * Provides reactive UI state, offline-first completed playback lookup, and quality/audio option builders.
 */
class OfflineDownloadRepository(
    private val offlineDownloadDao: OfflineDownloadDao,
    private val downloadEngine: OmniDownloadEngine,
    moshi: Moshi,
    private val availableBytesProvider: () -> Long = {
        StorageSpaceChecker.getAvailableBytes(downloadEngine.downloadDirectory)
    },
) {
    private val localSubsType = Types.newParameterizedType(List::class.java, DownloadedSubtitleTrack::class.java)
    private val localSubsAdapter = moshi.adapter<List<DownloadedSubtitleTrack>>(localSubsType)

    fun observeAllDownloads(): Flow<List<OfflineDownloadItem>> =
        offlineDownloadDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    fun observeDownloadsForMedia(mediaId: String): Flow<List<OfflineDownloadItem>> =
        offlineDownloadDao.observeByMediaId(mediaId).map { rows -> rows.map { it.toDomain() } }

    fun observeTotalBytes(): Flow<Long> = offlineDownloadDao.observeTotalBytes()

    suspend fun getCompletedDownload(
        mediaId: String,
        season: Int? = null,
        episode: Int? = null,
    ): OfflineDownloadItem? = withContext(Dispatchers.IO) {
        offlineDownloadDao.getCompletedForMedia(mediaId.trim(), season, episode)?.toDomain()
    }

    suspend fun getCompletedAnimeDownload(
        anilistId: Int,
        episodeId: String,
        episodeNumber: Int,
    ): OfflineDownloadItem? = withContext(Dispatchers.IO) {
        offlineDownloadDao.getCompletedForAnimeEpisode(anilistId.toString(), episodeId)?.toDomain()
            ?: offlineDownloadDao.getCompletedForMedia(anilistId.toString(), null, episodeNumber)?.toDomain()
    }

    suspend fun enqueueDownloadChecked(spec: DownloadRequestSpec): DownloadEnqueueResult =
        withContext(Dispatchers.IO) {
            val freeBytes = availableBytesProvider()
            if (!StorageSpaceChecker.hasEnoughStorage(freeBytes)) {
                return@withContext DownloadEnqueueResult.InsufficientStorage(
                    availableBytes = freeBytes,
                    requiredBytes = StorageSpaceChecker.MIN_REQUIRED_FREE_BYTES,
                )
            }
            val saved = downloadEngine.enqueueDownload(spec)?.toDomain()
            if (saved != null) {
                DownloadEnqueueResult.Enqueued(saved)
            } else {
                DownloadEnqueueResult.Failed
            }
        }

    suspend fun enqueueDownload(spec: DownloadRequestSpec): OfflineDownloadItem? =
        (enqueueDownloadChecked(spec) as? DownloadEnqueueResult.Enqueued)?.item

    suspend fun pauseDownload(downloadId: String) = withContext(Dispatchers.IO) {
        downloadEngine.pauseDownload(downloadId)
    }

    suspend fun resumeDownload(downloadId: String) = withContext(Dispatchers.IO) {
        downloadEngine.resumeDownload(downloadId)
    }

    suspend fun cancelDownload(downloadId: String) = withContext(Dispatchers.IO) {
        downloadEngine.cancelDownload(downloadId)
    }

    suspend fun deleteDownload(downloadId: String) = withContext(Dispatchers.IO) {
        downloadEngine.deleteDownload(downloadId)
    }

    suspend fun deleteAllDownloads() = withContext(Dispatchers.IO) {
        downloadEngine.deleteAllDownloads()
    }

    fun isWifiOnlyEnabled(): Boolean = downloadEngine.isWifiOnlyEnabled()

    fun setWifiOnlyDownloads(enabled: Boolean) {
        downloadEngine.setWifiOnlyDownloads(enabled)
    }

    suspend fun enqueueDirectUrlDownload(
        rawUrl: String,
        title: String,
        qualityLabel: String = "Original",
    ): OfflineDownloadItem? = withContext(Dispatchers.IO) {
        val safeUrl = com.example.core.UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return@withContext null
        val mime = when {
            safeUrl.contains(".m3u8", ignoreCase = true) -> "application/x-mpegURL"
            safeUrl.contains(".mpd", ignoreCase = true) -> "application/dash+xml"
            else -> "video/mp4"
        }
        val cleanTitle = title.trim().ifBlank {
            safeUrl.substringAfterLast('/').substringBefore('?').substringBeforeLast('.').ifBlank { "Direct Video" }
        }
        val spec = DownloadRequestSpec(
            mediaId = "direct_${safeUrl.hashCode()}",
            mediaType = DownloadMediaType.MOVIE,
            mediaSource = MediaSource.ARCHIVE_MOVIE,
            title = cleanTitle,
            streamUrl = safeUrl,
            mimeType = mime,
            qualityLabel = qualityLabel,
            audioLanguage = "Original",
        )
        downloadEngine.enqueueDownload(spec)?.toDomain()
    }

    private fun OfflineDownloadEntity.toDomain(): OfflineDownloadItem {
        val parsedSubs = runCatching {
            localSubsAdapter.fromJson(localSubtitlePaths).orEmpty()
        }.getOrDefault(emptyList())
        return OfflineDownloadItem(
            downloadId = downloadId,
            mediaId = mediaId,
            mediaType = DownloadMediaType.fromNameOrDefault(mediaType),
            mediaSource = MediaSource.fromNameOrNull(mediaSource) ?: MediaSource.CINEMETA_MOVIE,
            title = title,
            season = season,
            episode = episode,
            episodeId = episodeId,
            posterUrl = posterUrl,
            streamUrl = streamUrl,
            mimeType = mimeType,
            qualityLabel = qualityLabel,
            audioLanguage = audioLanguage,
            headers = AnimeStreamHeaders(
                referer = refererHeader,
                origin = originHeader,
                userAgent = userAgentHeader,
                cookie = cookieHeader,
            ).sanitized(),
            localSubtitles = parsedSubs,
            bytesDownloaded = bytesDownloaded.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            status = DownloadStatus.fromNameOrDefault(status),
            createdAt = createdAt,
        )
    }

    companion object {
        /**
         * Builds clean DownloadPickerOptions for Movies and TV Series from a [ResolvedPlayback],
         * offering standard MovieBox quality tiers (1080p, 720p, 480p, 360p Data Saver) plus any
         * resolved audio dub variants.
         */
        fun buildOptionsFromPlayback(
            playback: ResolvedPlayback,
            title: String,
            posterUrl: String?,
            season: Int? = null,
            episode: Int? = null,
        ): DownloadPickerOptions {
            val qualities = if (playback.availableQualities.isNotEmpty()) {
                playback.availableQualities.mapIndexed { idx, q ->
                    val isSaver = q.label.contains("360", ignoreCase = true) ||
                        q.label.contains("saver", ignoreCase = true)
                    DownloadQualityChoice(
                        id = "q_${idx}_${q.label}",
                        label = if (isSaver && !q.label.contains("Data Saver", ignoreCase = true)) {
                            "${q.label} Data Saver"
                        } else {
                            q.label
                        },
                        streamUrl = q.streamUrl,
                        mimeType = q.mimeType,
                        estimatedBytes = q.sizeBytes,
                        isDataSaver = isSaver,
                    )
                }
            } else {
                listOf(
                    DownloadQualityChoice(
                        id = "q_1080p",
                        label = "1080p Full HD",
                        streamUrl = playback.streamUrl,
                        mimeType = playback.mimeType,
                    ),
                    DownloadQualityChoice(
                        id = "q_720p",
                        label = "720p HD",
                        streamUrl = playback.streamUrl,
                        mimeType = playback.mimeType,
                    ),
                    DownloadQualityChoice(
                        id = "q_480p",
                        label = "480p Standard",
                        streamUrl = playback.streamUrl,
                        mimeType = playback.mimeType,
                    ),
                    DownloadQualityChoice(
                        id = "q_360p",
                        label = "360p Data Saver",
                        streamUrl = playback.streamUrl,
                        mimeType = playback.mimeType,
                        isDataSaver = true,
                    ),
                )
            }

            val audioChoices = if (playback.availableAudioVariants.isNotEmpty()) {
                playback.availableAudioVariants.map { v ->
                    DownloadAudioChoice(
                        id = v.id,
                        label = v.label,
                        languageCode = v.languageCode,
                        streamUrl = v.streamUrl,
                        mimeType = v.mimeType,
                        headers = v.headers,
                    )
                }
            } else {
                listOf(
                    DownloadAudioChoice(
                        id = "original",
                        label = "Original Audio",
                        languageCode = null,
                        streamUrl = playback.streamUrl,
                        mimeType = playback.mimeType,
                        headers = playback.headers,
                    ),
                )
            }

            return DownloadPickerOptions(
                mediaId = playback.exactId,
                mediaType = if (playback.source.isSeries) DownloadMediaType.SERIES else DownloadMediaType.MOVIE,
                mediaSource = playback.source,
                title = title,
                season = season,
                episode = episode,
                posterUrl = posterUrl,
                qualities = qualities,
                audioChoices = audioChoices,
                defaultHeaders = playback.headers,
                subtitles = playback.externalSubtitles,
            )
        }

        /**
         * Builds clean DownloadPickerOptions for an Anime episode from [AnimeResolvedStream].
         */
        fun buildOptionsFromAnimeStream(
            stream: AnimeResolvedStream,
            animeTitle: String,
            episodeTitle: String,
            posterUrl: String?,
            audioTrack: AnimeAudioTrack,
        ): DownloadPickerOptions {
            val qualities = if (stream.sources.isNotEmpty()) {
                stream.sources.mapIndexed { idx, src ->
                    val label = src.quality.takeIf { it.isNotBlank() } ?: "Auto HD"
                    val isSaver = label.contains("360", ignoreCase = true)
                    DownloadQualityChoice(
                        id = "anime_q_${idx}_$label",
                        label = if (isSaver) "$label Data Saver" else label,
                        streamUrl = src.url,
                        mimeType = if (src.isM3u8) "application/x-mpegURL" else "video/mp4",
                        isDataSaver = isSaver,
                    )
                }
            } else {
                listOf(
                    DownloadQualityChoice(
                        id = "anime_1080p",
                        label = "1080p Full HD",
                        streamUrl = stream.primaryUrl,
                        mimeType = "application/x-mpegURL",
                    ),
                    DownloadQualityChoice(
                        id = "anime_720p",
                        label = "720p HD",
                        streamUrl = stream.primaryUrl,
                        mimeType = "application/x-mpegURL",
                    ),
                    DownloadQualityChoice(
                        id = "anime_480p",
                        label = "480p Standard",
                        streamUrl = stream.primaryUrl,
                        mimeType = "application/x-mpegURL",
                    ),
                    DownloadQualityChoice(
                        id = "anime_360p",
                        label = "360p Data Saver",
                        streamUrl = stream.primaryUrl,
                        mimeType = "application/x-mpegURL",
                        isDataSaver = true,
                    ),
                )
            }

            val subs = stream.subtitles.map { sub ->
                ExternalSubtitleTrack(
                    label = sub.label,
                    url = sub.url,
                    mimeType = sub.mimeType,
                    language = sub.lang,
                )
            }

            return DownloadPickerOptions(
                mediaId = stream.anilistId.toString(),
                mediaType = DownloadMediaType.ANIME,
                mediaSource = MediaSource.TMDB_TV,
                title = "$animeTitle — $episodeTitle",
                season = null,
                episode = stream.episodeNumber,
                episodeId = stream.episodeId,
                posterUrl = posterUrl,
                qualities = qualities,
                audioChoices = listOf(
                    DownloadAudioChoice(
                        id = audioTrack.name,
                        label = if (audioTrack == AnimeAudioTrack.DUB) "English Dub" else "Japanese Sub",
                        languageCode = if (audioTrack == AnimeAudioTrack.DUB) "en" else "ja",
                        streamUrl = stream.primaryUrl,
                        mimeType = "application/x-mpegURL",
                        headers = stream.headers,
                    ),
                ),
                defaultHeaders = stream.headers,
                subtitles = subs,
            )
        }
    }
}
