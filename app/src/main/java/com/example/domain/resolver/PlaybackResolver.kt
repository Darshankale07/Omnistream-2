package com.example.domain.resolver

import com.example.core.AppLogger
import com.example.core.DurationUtils
import com.example.core.UrlSecurity
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveFileDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URLEncoder

import com.example.data.remote.provider.MediaStreamCoordinator
import com.example.data.remote.provider.StreamOrchestrator
import com.example.domain.model.AudioLanguagePreference

/**
 * Enforces the Correct-Video Rule:
 * - Resolves playback strictly by exact Archive.org identifier, exact IPTV-org channel ID,
 *   or exact IMDb/TMDB ID (+ season & episode for TV series) via StreamOrchestrator.
 * - Never matches by title or keyword, and never silently switches to a fallback video.
 * - Verifies Archive.org metadata (mediatype == "movies", playable mp4/m3u8, duration match, HTTPS).
 * - Verifies IPTV-org exact channel ID, non-NSFW, and HTTPS stream URL.
 */
class PlaybackResolver(
    private val archiveApi: ArchiveApi,
    private val iptvApi: IptvApi,
    private val mediaStreamCoordinator: MediaStreamCoordinator? = null,
    private val streamOrchestrator: StreamOrchestrator? = null,
) {
    private val iptvMutex = Mutex()
    private var cachedIptvChannels: Map<String, IptvChannelDto>? = null
    private var cachedIptvStreamsByChannel: Map<String, List<IptvStreamDto>>? = null

    suspend fun clearIptvMemoryCache() = iptvMutex.withLock {
        cachedIptvChannels = null
        cachedIptvStreamsByChannel = null
    }

    suspend fun isMediaStreamProviderConfigured(): Boolean =
        streamOrchestrator?.hasConfiguredProvider() == true ||
            mediaStreamCoordinator?.isConfigured() == true

    suspend fun getAvailableServers(): List<String> =
        streamOrchestrator?.getAvailableServerIds().orEmpty()

    suspend fun getServerStatuses(
        activeProviderId: String? = null,
    ): List<com.example.data.remote.provider.ServerStatusItem> =
        streamOrchestrator?.getServerStatuses(activeProviderId = activeProviderId).orEmpty()

    fun resetServerCircuit(providerId: String) {
        streamOrchestrator?.resetCircuit(providerId)
    }

    suspend fun invalidateMediaStreamCache(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ) {
        streamOrchestrator?.invalidateCache(
            source = source,
            exactId = exactId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
        val tmdbId = exactId.trim().toLongOrNull() ?: return
        mediaStreamCoordinator?.invalidateCache(
            source = source,
            tmdbId = tmdbId,
            seasonNumber = seasonNumber ?: 0,
            episodeNumber = episodeNumber ?: 0,
        )
    }

    suspend fun recoverAfterHttpError(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        failedProviderId: String?,
        httpStatusCode: Int?,
        wasFromCache: Boolean,
        alreadyRetriedSameProvider: Boolean,
        preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
    ): PlaybackResolutionResult {
        val orchestrator = streamOrchestrator
        if (orchestrator != null && source.supportsStreamAdapter) {
            return orchestrator.recoverAfterHttpError(
                source = source,
                exactId = exactId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                failedProviderId = failedProviderId,
                httpStatusCode = httpStatusCode,
                wasFromCache = wasFromCache,
                alreadyRetriedSameProvider = alreadyRetriedSameProvider,
                preferredAudioLanguage = preferredAudioLanguage,
            )
        }
        invalidateMediaStreamCache(source, exactId, seasonNumber, episodeNumber)
        return resolve(
            source = source,
            exactId = exactId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            forceRefresh = true,
            preferredAudioLanguage = preferredAudioLanguage,
        )
    }

    suspend fun resolve(
        source: MediaSource,
        exactId: String,
        expectedDurationSeconds: Long? = null,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        forceRefresh: Boolean = false,
        preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
        preferredProviderId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
    ): PlaybackResolutionResult = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        if (cleanId.isEmpty()) {
            return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }

        when (source) {
            MediaSource.CINEMETA_MOVIE,
            MediaSource.CINEMETA_SERIES,
            MediaSource.TMDB_MOVIE,
            MediaSource.TMDB_TV,
            -> {
                val orchestrator = streamOrchestrator
                if (orchestrator != null) {
                    return@withContext orchestrator.resolveStream(
                        source = source,
                        exactId = cleanId,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        preferredAudioLanguage = preferredAudioLanguage,
                        preferredProviderId = preferredProviderId,
                        excludeProviderIds = excludeProviderIds,
                        forceRefresh = forceRefresh,
                        expectedDurationSeconds = expectedDurationSeconds,
                    )
                }

                // Legacy fallback path for unit tests constructing PlaybackResolver with MediaStreamCoordinator only
                val coordinator = mediaStreamCoordinator
                    ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.INVALID_SOURCE)
                val tmdbId = cleanId.toLongOrNull()
                    ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                if (source.isSeries) {
                    val s = seasonNumber?.takeIf { it > 0 }
                        ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                    val e = episodeNumber?.takeIf { it > 0 }
                        ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
                    coordinator.resolveEpisode(
                        tmdbId = tmdbId,
                        seasonNumber = s,
                        episodeNumber = e,
                        forceRefresh = forceRefresh,
                    )
                } else {
                    coordinator.resolveMovie(tmdbId = tmdbId, forceRefresh = forceRefresh)
                }
            }

            MediaSource.TVMAZE_TV -> {
                val orchestrator = streamOrchestrator
                    ?: return@withContext PlaybackResolutionResult.Failure(PlaybackErrorReason.INVALID_SOURCE)
                orchestrator.resolveStream(
                    source = source,
                    exactId = cleanId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    preferredAudioLanguage = preferredAudioLanguage,
                    preferredProviderId = preferredProviderId,
                    excludeProviderIds = excludeProviderIds,
                    forceRefresh = forceRefresh,
                    expectedDurationSeconds = expectedDurationSeconds,
                )
            }

            MediaSource.ARCHIVE_MOVIE -> resolveArchiveMovie(cleanId, expectedDurationSeconds)
            MediaSource.IPTV_CHANNEL -> resolveIptvChannel(cleanId)
            MediaSource.ANIME -> PlaybackResolutionResult.Failure(PlaybackErrorReason.INVALID_SOURCE)
        }
    }

    private suspend fun resolveArchiveMovie(
        exactIdentifier: String,
        expectedDurationSeconds: Long?,
    ): PlaybackResolutionResult {
        val metadataResponse = try {
            archiveApi.getMetadata(exactIdentifier)
        } catch (e: Exception) {
            AppLogger.w("PlaybackResolver", "Archive metadata fetch failed for $exactIdentifier", e)
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }

        val meta = metadataResponse.metadata
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)

        // 1. Strict exact ID verification
        if (meta.identifier?.trim() != exactIdentifier) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)
        }

        // 2. Must be mediatype == "movies" and NOT borrow-only or gameplay/AMV/reaction clips
        if (!meta.mediatype.equals("movies", ignoreCase = true)) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)
        }
        if (isBlockedArchiveMetadata(meta.collection, meta.subject, meta.title)) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE)
        }

        // 3. Find playable high-quality video files (ban _512kb.mp4, .ogv, thumbnails, audio-only)
        val playableFiles = metadataResponse.files.filter { isPlayableVideoFile(it) }
        if (playableFiles.isEmpty()) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val targetExpectedDuration = expectedDurationSeconds?.takeIf { it > 0L }
            ?: DurationUtils.parseDurationSeconds(meta.runtime)

        // 4. Rank candidates strictly by source == "original" first, then descending byte size
        val sortedCandidates = rankArchiveVideoFiles(playableFiles)

        // 5. Verify duration roughly matches expected duration
        val matchingDurationCandidate = sortedCandidates.firstOrNull { candidate ->
            val fileDuration = DurationUtils.parseDurationSeconds(candidate.length)
            DurationUtils.durationRoughlyMatches(
                expectedSeconds = targetExpectedDuration,
                actualSeconds = fileDuration,
            )
        } ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.DURATION_MISMATCH)

        val chosenFileName = matchingDurationCandidate.name?.trim()
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

        val streamUrl = buildArchiveHttpsUrl(
            identifier = exactIdentifier,
            server = metadataResponse.server,
            dir = metadataResponse.dir,
            fileName = chosenFileName,
        ) ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)

        val lowerChosen = chosenFileName.lowercase()
        val mimeType = when {
            lowerChosen.endsWith(".m3u8") -> "application/x-mpegURL"
            lowerChosen.endsWith(".mpd") -> "application/dash+xml"
            lowerChosen.endsWith(".mkv") -> "video/x-matroska"
            else -> "video/mp4"
        }

        val subtitles = metadataResponse.files.mapNotNull { file ->
            val name = file.name?.trim().orEmpty()
            val lower = name.lowercase()
            val subMime = when {
                lower.endsWith(".vtt") -> "text/vtt"
                lower.endsWith(".srt") -> "application/x-subrip"
                else -> null
            } ?: return@mapNotNull null

            val subUrl = buildArchiveHttpsUrl(
                identifier = exactIdentifier,
                server = metadataResponse.server,
                dir = metadataResponse.dir,
                fileName = name,
            ) ?: return@mapNotNull null

            ExternalSubtitleTrack(
                label = name.substringAfterLast('/'),
                url = subUrl,
                mimeType = subMime,
            )
        }

        val resolvedDuration = DurationUtils.parseDurationSeconds(matchingDurationCandidate.length)
            ?: targetExpectedDuration

        return PlaybackResolutionResult.Success(
            ResolvedPlayback(
                exactId = exactIdentifier,
                source = MediaSource.ARCHIVE_MOVIE,
                title = meta.title?.takeIf { it.isNotBlank() } ?: exactIdentifier,
                streamUrl = streamUrl,
                mimeType = mimeType,
                durationSeconds = resolvedDuration,
                isLive = false,
                externalSubtitles = subtitles,
            ),
        )
    }

    private suspend fun resolveIptvChannel(exactChannelId: String): PlaybackResolutionResult {
        val (channelsMap, streamsByChannel) = try {
            loadIptvIndex()
        } catch (e: Exception) {
            AppLogger.w("PlaybackResolver", "IPTV index load failed for $exactChannelId", e)
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
        }

        // Strict exact channel ID lookup — never match by channel name or keyword
        val channel = channelsMap[exactChannelId]
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH)

        if (channel.isNsfw == true) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NSFW_BLOCKED)
        }

        val candidateStreams = streamsByChannel[exactChannelId].orEmpty()
            .filter { !it.url.isNullOrBlank() }

        if (candidateStreams.isEmpty()) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
        }

        val httpsStreams = candidateStreams.filter { UrlSecurity.isSafeHttpsUrl(it.url) }
        if (httpsStreams.isEmpty()) {
            return PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)
        }

        val preferred = httpsStreams.firstOrNull {
            it.url.orEmpty().lowercase().contains(".m3u8")
        } ?: httpsStreams.first()

        val streamUrl = UrlSecurity.sanitizeHttpsUrlOrNull(preferred.url)
            ?: return PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM)

        val mimeType = if (streamUrl.lowercase().contains(".m3u8")) {
            "application/x-mpegURL"
        } else {
            "video/mp4"
        }

        return PlaybackResolutionResult.Success(
            ResolvedPlayback(
                exactId = exactChannelId,
                source = MediaSource.IPTV_CHANNEL,
                title = channel.name,
                streamUrl = streamUrl,
                mimeType = mimeType,
                durationSeconds = null,
                isLive = true,
            ),
        )
    }

    private suspend fun loadIptvIndex(): Pair<Map<String, IptvChannelDto>, Map<String, List<IptvStreamDto>>> =
        iptvMutex.withLock {
            val existingChannels = cachedIptvChannels
            val existingStreams = cachedIptvStreamsByChannel
            if (existingChannels != null && existingStreams != null) {
                return@withLock existingChannels to existingStreams
            }
            val channels = iptvApi.getChannels().associateBy { it.id }
            val streams = iptvApi.getStreams()
                .filter { !it.channel.isNullOrBlank() }
                .groupBy { it.channel!! }
            cachedIptvChannels = channels
            cachedIptvStreamsByChannel = streams
            channels to streams
        }

    private fun isPlayableVideoFile(file: ArchiveFileDto): Boolean =
        isAllowedArchiveVideoFile(file)

    private fun buildArchiveHttpsUrl(
        identifier: String,
        server: String?,
        dir: String?,
        fileName: String,
    ): String? {
        val encodedFilePath = fileName.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        val rawUrl = if (!server.isNullOrBlank() && !dir.isNullOrBlank()) {
            val trimmedServer = server.trim()
            if (trimmedServer.startsWith("http://", ignoreCase = true)) {
                return null
            }
            val host = trimmedServer.removePrefix("https://").removePrefix("HTTPS://").trimEnd('/')
            val cleanDir = if (dir.startsWith("/")) dir.trimEnd('/') else "/${dir.trimEnd('/')}"
            "https://$host$cleanDir/$encodedFilePath"
        } else {
            val encodedId = URLEncoder.encode(identifier, "UTF-8").replace("+", "%20")
            "https://archive.org/download/$encodedId/$encodedFilePath"
        }
        return UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)
    }

    companion object {
        private val BLOCKED_ARCHIVE_COLLECTIONS = setOf(
            "inlibrary",
            "printdisabled",
            "lending",
        )

        private val BLOCKED_ARCHIVE_SUBJECT_TOKENS = listOf(
            "gameplay",
            "gaming",
            "walkthrough",
            "playthrough",
            "let's play",
            "lets play",
            "amv",
            "reaction",
            "review",
        )

        fun isBlockedArchiveMetadata(
            collections: List<String>,
            subjects: List<String>,
            title: String? = null,
        ): Boolean {
            if (collections.any { it.trim().lowercase() in BLOCKED_ARCHIVE_COLLECTIONS }) {
                return true
            }
            val subjectTokens = subjects.map { it.trim().lowercase() }
            if (subjectTokens.any { sub ->
                    BLOCKED_ARCHIVE_SUBJECT_TOKENS.any { banned ->
                        sub == banned || Regex("""\b${Regex.escape(banned)}\b""").containsMatchIn(sub)
                    }
                }
            ) {
                return true
            }
            val titleLower = title.orEmpty().lowercase()
            if (Regex("""\b(gameplay|walkthrough|playthrough|amv|reaction)\b""").containsMatchIn(titleLower)) {
                return true
            }
            return false
        }

        fun isAllowedArchiveVideoFile(file: ArchiveFileDto): Boolean {
            val name = file.name?.trim().orEmpty()
            if (name.isEmpty()) return false
            val lower = name.lowercase()
            // Strictly ban low-bitrate _512kb.mp4 derivatives and .ogv legacy streams
            if (lower.endsWith("_512kb.mp4") || lower.contains("_512kb.") || lower.endsWith(".ogv")) {
                return false
            }
            val isSupportedExt = lower.endsWith(".mp4") ||
                lower.endsWith(".m3u8") ||
                lower.endsWith(".mpd") ||
                lower.endsWith(".mkv")
            if (!isSupportedExt) return false

            val formatLower = file.format.orEmpty().lowercase()
            if (formatLower.contains("512kb") ||
                formatLower.contains("ogg") ||
                formatLower.contains("thumbnail") ||
                formatLower.contains("audio")
            ) {
                return false
            }
            return true
        }

        /**
         * Ranks Archive.org `/metadata/{id}` video candidates strictly by:
         * 1. `source == "original"` first
         * 2. Descending byte size (`size`)
         * 3. Longest valid duration as tie-breaker
         */
        fun rankArchiveVideoFiles(files: List<ArchiveFileDto>): List<ArchiveFileDto> =
            files.filter { isAllowedArchiveVideoFile(it) }
                .sortedWith(
                    compareByDescending<ArchiveFileDto> {
                        it.source?.trim().equals("original", ignoreCase = true)
                    }.thenByDescending {
                        it.size?.trim()?.toLongOrNull() ?: 0L
                    }.thenByDescending {
                        DurationUtils.parseDurationSeconds(it.length) ?: 0L
                    },
                )
    }
}
