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
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Repository coordinating offline downloads in Room and Media3 [OmniDownloadEngine].
 * Provides reactive UI state, offline-first completed playback lookup, Media3 DownloadHelper
 * adaptive track inspection, Hindi-first audio selection, and zero-orphan cleanup.
 */
class OfflineDownloadRepository(
    private val offlineDownloadDao: OfflineDownloadDao,
    private val downloadEngine: OmniDownloadEngine,
    moshi: Moshi,
    private val trackInspector: DownloadTrackInspector? = null,
    private val availableBytesProvider: () -> Long = {
        StorageSpaceChecker.getAvailableBytes(downloadEngine.downloadDirectory)
    },
) {
    private val localSubsType = Types.newParameterizedType(List::class.java, DownloadedSubtitleTrack::class.java)
    private val localSubsAdapter = moshi.adapter<List<DownloadedSubtitleTrack>>(localSubsType)
    private val customHeadersAdapter = moshi.adapter(DownloadCustomHeadersDto::class.java)

    fun observeAllDownloads(): Flow<List<OfflineDownloadItem>> =
        offlineDownloadDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    fun observeDownloadsForMedia(mediaId: String): Flow<List<OfflineDownloadItem>> =
        offlineDownloadDao.observeByMediaId(mediaId).map { rows -> rows.map { it.toDomain() } }

    fun observeTotalBytes(): Flow<Long> = offlineDownloadDao.observeTotalBytes()

    fun getAvailableStorageBytes(): Long = availableBytesProvider()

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

    suspend fun inspectAndBuildOptionsFromPlayback(
        playback: ResolvedPlayback,
        title: String,
        posterUrl: String?,
        seriesTitle: String? = null,
        season: Int? = null,
        episode: Int? = null,
    ): DownloadPickerOptions {
        val base = buildOptionsFromPlayback(
            playback = playback,
            title = title,
            posterUrl = posterUrl,
            seriesTitle = seriesTitle,
            season = season,
            episode = episode,
        )
        val inspected = withTimeoutOrNull(TRACK_INSPECT_TIMEOUT_MS) {
            runCatching {
                trackInspector?.inspectAdaptiveManifest(
                    streamUrl = playback.streamUrl,
                    mimeType = playback.mimeType,
                    headers = playback.effectiveHeadersMap(),
                    expectedDurationSeconds = playback.durationSeconds,
                )
            }.getOrNull()
        } ?: return base

        return mergeInspectedTracks(base, inspected)
    }

    suspend fun inspectAndBuildOptionsFromAnimeStream(
        stream: AnimeResolvedStream,
        animeTitle: String,
        episodeTitle: String,
        posterUrl: String?,
        audioTrack: AnimeAudioTrack,
    ): DownloadPickerOptions {
        val base = buildOptionsFromAnimeStream(
            stream = stream,
            animeTitle = animeTitle,
            episodeTitle = episodeTitle,
            posterUrl = posterUrl,
            audioTrack = audioTrack,
        )
        val inspected = withTimeoutOrNull(TRACK_INSPECT_TIMEOUT_MS) {
            runCatching {
                trackInspector?.inspectAdaptiveManifest(
                    streamUrl = stream.primaryUrl,
                    mimeType = if (stream.primaryUrl.contains(".m3u8", ignoreCase = true)) {
                        "application/x-mpegURL"
                    } else {
                        "video/mp4"
                    },
                    headers = stream.requestHeaders.ifEmpty { stream.headers.toRequestProperties() },
                    expectedDurationSeconds = 1_440L,
                )
            }.getOrNull()
        } ?: return base

        return mergeInspectedTracks(base, inspected)
    }

    fun isDownloadableStream(streamUrl: String, title: String? = null): Boolean =
        downloadEngine.isDownloadableStream(streamUrl, title)

    suspend fun enqueueDownloadChecked(spec: DownloadRequestSpec): DownloadEnqueueResult =
        withContext(Dispatchers.IO) {
            if (!downloadEngine.isDownloadableStream(spec.streamUrl, spec.title)) {
                return@withContext DownloadEnqueueResult.BlockedStream(
                    message = BLOCKED_STREAM_MESSAGE,
                )
            }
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

    suspend fun resumeDownload(downloadId: String): DownloadResumeResult = withContext(Dispatchers.IO) {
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
            safeUrl.contains(".mkv", ignoreCase = true) -> "video/x-matroska"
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

    private fun mergeInspectedTracks(
        base: DownloadPickerOptions,
        inspected: InspectedAdaptiveTracks,
    ): DownloadPickerOptions {
        val mergedQualities = if (inspected.qualities.isNotEmpty()) inspected.qualities else base.qualities
        val mergedAudio = if (inspected.audioChoices.isNotEmpty()) {
            val combined = buildList {
                // Keep any standalone Hindi audio track first, then embedded Hindi, then others
                addAll(base.audioChoices.filter { !it.standaloneAudioUrl.isNullOrBlank() })
                addAll(inspected.audioChoices)
                base.audioChoices.forEach { existing ->
                    if (none { it.label.equals(existing.label, ignoreCase = true) }) {
                        add(existing)
                    }
                }
            }.sortedByDescending { it.isHindi }
            combined
        } else {
            base.audioChoices
        }
        return base.copy(
            qualities = mergedQualities,
            audioChoices = mergedAudio,
        )
    }

    private fun OfflineDownloadEntity.toDomain(): OfflineDownloadItem {
        val parsedSubs = runCatching {
            localSubsAdapter.fromJson(localSubtitlePaths).orEmpty()
        }.getOrDefault(emptyList())
        val parsedCustomHeaders = runCatching {
            customHeadersAdapter.fromJson(customHeadersJson)?.headers.orEmpty()
        }.getOrDefault(emptyMap())
        return OfflineDownloadItem(
            downloadId = downloadId,
            mediaId = mediaId,
            mediaType = DownloadMediaType.fromNameOrDefault(mediaType),
            mediaSource = MediaSource.fromNameOrNull(mediaSource) ?: MediaSource.CINEMETA_MOVIE,
            title = title,
            seriesTitle = seriesTitle,
            season = season,
            episode = episode,
            episodeId = episodeId,
            posterUrl = posterUrl,
            localPosterPath = localPosterPath,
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
            customHeaders = parsedCustomHeaders,
            localSubtitles = parsedSubs,
            standaloneAudioUrl = standaloneAudioUrl,
            localAudioPath = localAudioPath,
            bytesDownloaded = bytesDownloaded.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            audioDownloadedBytes = audioDownloadedBytes.coerceAtLeast(0L),
            audioTotalBytes = audioTotalBytes.coerceAtLeast(0L),
            status = DownloadStatus.fromNameOrDefault(status),
            createdAt = createdAt,
        )
    }

    companion object {
        const val BLOCKED_STREAM_MESSAGE = "This stream cannot be saved offline. Try another source."
        const val NO_PLAYABLE_STREAMS_MESSAGE = "No playable streams found from active sources."
        const val TIMEOUT_STREAM_MESSAGE = "Stream resolution timed out after 12s — no active source responded."
        private const val TRACK_INSPECT_TIMEOUT_MS = 3_500L

        /**
         * Builds honest [DownloadPickerOptions] for Movies and TV Series from a [ResolvedPlayback],
         * only listing quality tiers and audio tracks actually reported by the resolved stream.
         */
        fun buildOptionsFromPlayback(
            playback: ResolvedPlayback,
            title: String,
            posterUrl: String?,
            seriesTitle: String? = null,
            season: Int? = null,
            episode: Int? = null,
        ): DownloadPickerOptions {
            val qualities = if (playback.availableQualities.isNotEmpty()) {
                playback.availableQualities.mapIndexed { idx, q ->
                    val height = q.resolutionHeight
                    val isSaver = (height != null && height <= 480) ||
                        q.label.contains("480", ignoreCase = true) ||
                        q.label.contains("360", ignoreCase = true) ||
                        q.label.contains("saver", ignoreCase = true)
                    val cleanLabel = when {
                        isSaver && !q.label.contains("Data Saver", ignoreCase = true) ->
                            "${q.label} (Data Saver)"
                        else -> q.label
                    }
                    DownloadQualityChoice(
                        id = "q_${idx}_${q.label}",
                        label = cleanLabel,
                        streamUrl = q.streamUrl,
                        mimeType = q.mimeType,
                        estimatedBytes = q.sizeBytes,
                        isDataSaver = isSaver,
                        resolutionHeight = height,
                    )
                }
            } else {
                listOf(
                    DownloadQualityChoice(
                        id = "q_auto",
                        label = "Auto (Original)",
                        streamUrl = playback.streamUrl,
                        mimeType = playback.mimeType,
                        resolutionHeight = null,
                    ),
                )
            }

            val audioChoices = buildList {
                // 1. Standalone Hindi / dubbed audio URL (merged during offline playback via MergingMediaSource)
                if (!playback.standaloneAudioUrl.isNullOrBlank()) {
                    val standaloneLabel = playback.standaloneAudioLanguage?.takeIf { it.isNotBlank() } ?: "Hindi"
                    val isHindi = standaloneLabel.contains("hindi", ignoreCase = true)
                    add(
                        DownloadAudioChoice(
                            id = "standalone_${standaloneLabel.lowercase()}",
                            label = if (isHindi) "Hindi" else standaloneLabel,
                            languageCode = if (isHindi) "hi" else null,
                            streamUrl = playback.streamUrl,
                            mimeType = playback.mimeType,
                            headers = playback.headers,
                            standaloneAudioUrl = playback.standaloneAudioUrl,
                            isHindi = isHindi,
                        ),
                    )
                }

                // 2. Explicit audio variants resolved from provider
                playback.availableAudioVariants.forEach { v ->
                    val isHindi = v.languageCode.equals("hi", ignoreCase = true) ||
                        v.label.contains("hindi", ignoreCase = true)
                    if (none { it.label.equals(v.label, ignoreCase = true) }) {
                        add(
                            DownloadAudioChoice(
                                id = v.id,
                                label = v.label,
                                languageCode = v.languageCode,
                                streamUrl = v.streamUrl,
                                mimeType = v.mimeType,
                                headers = v.headers,
                                isHindi = isHindi,
                            ),
                        )
                    }
                }

                // 3. Language tags detected on the primary stream (e.g., Hindi / Dual Audio / English)
                if (isEmpty() && playback.audioLanguages.isNotEmpty()) {
                    playback.audioLanguages.forEachIndexed { idx, lang ->
                        val isHindi = lang.contains("hindi", ignoreCase = true) ||
                            lang.contains("dual", ignoreCase = true)
                        add(
                            DownloadAudioChoice(
                                id = "lang_${idx}_${lang.lowercase()}",
                                label = lang,
                                languageCode = when {
                                    isHindi -> "hi"
                                    lang.contains("english", ignoreCase = true) -> "en"
                                    lang.contains("japanese", ignoreCase = true) -> "ja"
                                    else -> null
                                },
                                streamUrl = playback.streamUrl,
                                mimeType = playback.mimeType,
                                headers = playback.headers,
                                isHindi = isHindi,
                            ),
                        )
                    }
                }

                if (isEmpty()) {
                    add(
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
            }.sortedByDescending { it.isHindi }

            return DownloadPickerOptions(
                mediaId = playback.exactId,
                mediaType = if (playback.source.isSeries) DownloadMediaType.SERIES else DownloadMediaType.MOVIE,
                mediaSource = playback.source,
                title = title,
                seriesTitle = seriesTitle ?: if (playback.source.isSeries) title.substringBefore(" — ").trim() else null,
                season = season,
                episode = episode,
                posterUrl = posterUrl,
                qualities = qualities,
                audioChoices = audioChoices,
                defaultHeaders = playback.headers,
                customHeaders = playback.effectiveHeadersMap(),
                subtitles = playback.externalSubtitles,
            )
        }

        /**
         * Builds clean [DownloadPickerOptions] for an Anime episode from [AnimeResolvedStream],
         * defaulting to **Hindi** whenever available (including standalone Hindi audio tracks).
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
                    val rawQuality = src.quality.trim()
                    val label = when {
                        rawQuality.isBlank() ||
                            rawQuality.equals("auto", ignoreCase = true) ||
                            rawQuality.equals("default", ignoreCase = true) -> "Auto (Original)"
                        else -> rawQuality
                    }
                    val isSaver = label.contains("480", ignoreCase = true) ||
                        label.contains("360", ignoreCase = true)
                    DownloadQualityChoice(
                        id = "anime_q_${idx}_$label",
                        label = if (isSaver && !label.contains("Data Saver", ignoreCase = true)) {
                            "$label (Data Saver)"
                        } else {
                            label
                        },
                        streamUrl = src.url,
                        mimeType = if (src.isM3u8) "application/x-mpegURL" else "video/mp4",
                        isDataSaver = isSaver,
                    )
                }
            } else {
                listOf(
                    DownloadQualityChoice(
                        id = "anime_auto",
                        label = "Auto (Original)",
                        streamUrl = stream.primaryUrl,
                        mimeType = if (stream.primaryUrl.contains(".m3u8", ignoreCase = true)) {
                            "application/x-mpegURL"
                        } else {
                            "video/mp4"
                        },
                        resolutionHeight = null,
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

            val audioChoices = buildList {
                if (!stream.standaloneAudioUrl.isNullOrBlank()) {
                    val label = stream.standaloneAudioLanguage?.takeIf { it.isNotBlank() } ?: "Hindi"
                    val isHindi = label.contains("hindi", ignoreCase = true)
                    add(
                        DownloadAudioChoice(
                            id = "anime_standalone_${label.lowercase()}",
                            label = if (isHindi) "Hindi" else label,
                            languageCode = if (isHindi) "hi" else null,
                            streamUrl = stream.primaryUrl,
                            mimeType = if (stream.primaryUrl.contains(".m3u8", ignoreCase = true)) {
                                "application/x-mpegURL"
                            } else {
                                "video/mp4"
                            },
                            headers = stream.headers,
                            standaloneAudioUrl = stream.standaloneAudioUrl,
                            isHindi = isHindi,
                        ),
                    )
                }
                stream.availableAudioVariants.forEach { variant ->
                    val isHindi = variant.languageCode.equals("hi", ignoreCase = true) ||
                        variant.label.contains("hindi", ignoreCase = true)
                    if (none { it.label.equals(variant.label, ignoreCase = true) }) {
                        add(
                            DownloadAudioChoice(
                                id = variant.id,
                                label = variant.label,
                                languageCode = variant.languageCode,
                                streamUrl = variant.streamUrl,
                                mimeType = if (variant.streamUrl.contains(".m3u8", ignoreCase = true)) {
                                    "application/x-mpegURL"
                                } else {
                                    "video/mp4"
                                },
                                headers = variant.headers,
                                isHindi = isHindi,
                            ),
                        )
                    }
                }
                if (isEmpty() && stream.audioLanguages.isNotEmpty()) {
                    stream.audioLanguages.forEachIndexed { idx, lang ->
                        val isHindi = lang.contains("hindi", ignoreCase = true) ||
                            lang.contains("dual", ignoreCase = true)
                        add(
                            DownloadAudioChoice(
                                id = "anime_lang_${idx}_${lang.lowercase()}",
                                label = lang,
                                languageCode = when {
                                    isHindi -> "hi"
                                    lang.contains("english", ignoreCase = true) -> "en"
                                    lang.contains("japanese", ignoreCase = true) -> "ja"
                                    else -> null
                                },
                                streamUrl = stream.primaryUrl,
                                mimeType = if (stream.primaryUrl.contains(".m3u8", ignoreCase = true)) {
                                    "application/x-mpegURL"
                                } else {
                                    "video/mp4"
                                },
                                headers = stream.headers,
                                isHindi = isHindi,
                            ),
                        )
                    }
                }
                if (isEmpty()) {
                    add(
                        DownloadAudioChoice(
                            id = "anime_original",
                            label = "Original Audio",
                            languageCode = null,
                            streamUrl = stream.primaryUrl,
                            mimeType = if (stream.primaryUrl.contains(".m3u8", ignoreCase = true)) {
                                "application/x-mpegURL"
                            } else {
                                "video/mp4"
                            },
                            headers = stream.headers,
                            isHindi = false,
                        ),
                    )
                }
            }.sortedByDescending { it.isHindi }

            return DownloadPickerOptions(
                mediaId = stream.anilistId.toString(),
                mediaType = DownloadMediaType.ANIME,
                mediaSource = MediaSource.ANIME,
                title = "$animeTitle — $episodeTitle",
                seriesTitle = animeTitle,
                season = null,
                episode = stream.episodeNumber,
                episodeId = stream.episodeId,
                posterUrl = posterUrl,
                qualities = qualities,
                audioChoices = audioChoices,
                defaultHeaders = stream.headers,
                customHeaders = stream.requestHeaders.ifEmpty { stream.headers.toRequestProperties() },
                subtitles = subs,
            )
        }
    }
}
