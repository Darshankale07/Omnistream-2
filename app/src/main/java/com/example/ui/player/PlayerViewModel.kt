package com.example.ui.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.domain.model.VideoQualityOption
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.core.AppLogger
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.core.UrlSecurity
import com.example.data.download.DownloadEnqueueResult
import com.example.data.download.DownloadMediaType
import com.example.data.download.DownloadRequestSpec
import com.example.data.download.OfflineDownloadRepository
import com.example.data.download.StorageSpaceChecker
import com.example.ui.download.DownloadSheetUiState
import java.io.File
import com.example.data.local.entity.ContentReactionType
import com.example.data.remote.provider.MirrorHealthScorer
import com.example.data.remote.provider.ServerHealthBadge
import com.example.data.remote.provider.ServerStatusItem
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.subtitles.OnlineSubtitleSearchRepository
import com.example.data.remote.subtitles.OpenSubtitlesV3Client
import com.example.data.remote.subtitles.SkipSegment
import com.example.data.remote.subtitles.SkipSegmentType
import com.example.data.remote.subtitles.SkipSegmentsRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RecommendationRepository
import com.example.data.repository.RepoResult
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ExternalSubtitleTrack
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackRequest
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.PlaybackType
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.StreamQualityOption
import com.example.domain.model.SubtitleLanguagePreference
import com.example.domain.model.TvEpisode
import com.example.domain.model.VerifiedBackupStream
import com.example.domain.resolver.PlaybackResolver
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class EmbeddedSubtitleOption(
    val id: String,
    val label: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val selected: Boolean,
)

data class SkipUndoToastState(
    val segmentId: String,
    val segmentLabel: String,
    val previousPositionMs: Long,
    val skippedToMs: Long,
)

data class PlayerUiState(
    val title: String = "",
    val isLive: Boolean = false,
    val isSeries: Boolean = false,
    val isAnime: Boolean = false,
    val supportsServerSwitch: Boolean = false,
    val isResolving: Boolean = true,
    val isRecoveringStream: Boolean = false,
    val isReconnecting: Boolean = false,
    val reconnectAttempt: Int = 0,
    val loadingStatusText: String? = null,
    val isBuffering: Boolean = false,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val selectedQuality: VideoQualityOption = VideoQualityOption.AUTO,
    val selectedQualityLabel: String = "Auto",
    val embeddedVideoTracks: List<EmbeddedVideoQualityOption> = emptyList(),
    val providerQualities: List<StreamQualityOption> = emptyList(),
    val activeProviderQualityUrl: String? = null,
    val aspectRatioMode: OttAspectRatioMode = OttAspectRatioMode.FIT,
    val providerId: String? = null,
    val activeServerDisplayName: String? = null,
    val availableServers: List<String> = emptyList(),
    val serverStatuses: List<ServerStatusItem> = emptyList(),
    val connectingServerName: String? = null,
    val fallbackTrailerYoutubeId: String? = null,
    val embedWebUrl: String? = null,
    val isOfflineError: Boolean = false,
    val skipSegments: List<SkipSegment> = emptyList(),
    val skipIntroButtonEnabled: Boolean = true,
    val autoSkipIntrosAndRecaps: Boolean = false,
    val autoSkipUndoToast: SkipUndoToastState? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val availableSeasons: List<Int> = emptyList(),
    val seasonEpisodes: List<TvEpisode> = emptyList(),
    val animeAudioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    val animeEpisodes: List<AnimeEpisode> = emptyList(),
    val hasNextEpisode: Boolean = false,
    val nextEpisodeNumber: Int? = null,
    val nextEpisodeLabel: String? = null,
    val nextEpisodePreResolved: Boolean = false,
    val error: FriendlyError? = null,
    val embeddedAudioTracks: List<EmbeddedAudioOption> = emptyList(),
    val audioVariants: List<StreamAudioVariant> = emptyList(),
    val activeAudioVariantId: String? = null,
    val embeddedSubtitles: List<EmbeddedSubtitleOption> = emptyList(),
    val externalSubtitles: List<ExternalSubtitleTrack> = emptyList(),
    val selectedSubtitleLabel: String? = null,
    val localSubtitleName: String? = null,
    val subtitleStyle: SubtitleStylePreferences = SubtitleStylePreferences(),
    val subtitleOffsetMs: Long = 0L,
    val audioSyncOffsetMs: Long = 0L,
    val isFetchingFallbackSubtitles: Boolean = false,
    // Dual-Mode Watch Screen metadata & quick actions
    val baseTitle: String = "",
    val posterUrl: String? = null,
    val overview: String = "",
    val year: String? = null,
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val isInMyList: Boolean = false,
    val isDownloadEnqueued: Boolean = false,
    val downloadSheetState: DownloadSheetUiState = DownloadSheetUiState.Hidden,
    val upNextItems: List<MediaItem> = emptyList(),
    // Pro Audio DSP, Video Calibration & Power Tools
    val audioDsp: AudioDspState = AudioDspState(),
    val videoCalibration: VideoCalibrationState = VideoCalibrationState(),
    val abRepeat: AbRepeatLoopState = AbRepeatLoopState(),
    val sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF,
    val sleepTimerRemainingMs: Long? = null,
    val isAudioOnlyBackground: Boolean = false,
    // Zero-restart live online subtitles & bilingual dual-subtitles
    val primaryOverlayCueText: String? = null,
    val secondarySubtitleLabel: String? = null,
    val secondaryOverlayCueText: String? = null,
    val onlineSubtitleResults: List<ExternalSubtitleTrack> = emptyList(),
    val isSearchingOnlineSubtitles: Boolean = false,
    // Cast LAN bridge, External player & Watch Party
    val activeStreamUrl: String? = null,
    val lanCastUrl: String? = null,
    val watchParty: WatchPartyState = WatchPartyState(),
    val selectedReaction: ContentReactionType? = null,
    val showPostWatchReactionPrompt: Boolean = false,
    val snackbarMessage: String? = null,
) {
    val hasEpisodesDrawer: Boolean
        get() = (isSeries && seasonEpisodes.isNotEmpty()) || (isAnime && animeEpisodes.isNotEmpty())

    val isPlayingTrailer: Boolean
        get() = !fallbackTrailerYoutubeId.isNullOrBlank() && error == null

    val isPlayingEmbed: Boolean
        get() = !embedWebUrl.isNullOrBlank() && error == null
}

/**
 * Unified ExoPlayer ViewModel handling Movies, TV Series, Anime, Archive.org, Live TV,
 * and Offline Downloads with a single PlaybackRequest model, dynamic per-stream HTTP header
 * injection, live HLS/DASH + provider quality selection, multi-audio/dubbing selection,
 * OpenSubtitles v3 + Stremio addon subtitle fallback, AniSkip/IntroDB auto-skip,
 * OmniCodecResourceCoordinator hardware/software codec management, and real subtitle timing sync.
 */
@OptIn(UnstableApi::class)
class PlayerViewModel(
    private val appContext: Context,
    private val mediaHttpClient: OkHttpClient,
    private val playbackResolver: PlaybackResolver?,
    private val catalogRepository: CatalogRepository?,
    private val libraryRepository: LibraryRepository?,
    private val request: PlaybackRequest,
    private val settingsStore: SecureSettingsStore? = null,
    private val animeRepository: AnimeRepository? = null,
    private val offlineDownloadRepository: OfflineDownloadRepository? = null,
    private val offlineCache: Cache? = null,
    private val openSubtitlesClient: OpenSubtitlesV3Client? = null,
    private val stremioAddonProvidersSupplier: (suspend () -> List<StremioAddonProvider>)? = null,
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build(),
    private val exoPlayerCreator: ((Map<String, String>) -> ExoPlayer?)? = null,
    private val isNetworkAvailableProvider: () -> Boolean = { isDeviceOnline(appContext) },
    private val skipSegmentsRepository: SkipSegmentsRepository? = null,
    private val onlineSubtitleSearchRepository: OnlineSubtitleSearchRepository? = null,
    private val recommendationRepository: RecommendationRepository? = null,
    private val mirrorHealthScorer: MirrorHealthScorer? = null,
    private val hostHeaderRulesProvider: ((String) -> Map<String, String>)? = null,
    private val pipActionController: PipActionController? = null,
) : ViewModel() {

    private val source: MediaSource = request.source
    private val exactId: String = request.exactId
    private val initialTitle: String = request.title
    private val expectedDurationSec: Long? = request.expectedDurationSec
    private val anilistId: Int = request.anilistIdOrNull ?: 0

    private var currentSeasonNumber: Int? = request.seasonNumber?.takeIf { it > 0 }
    private var currentEpisodeNumber: Int? = request.episodeNumber?.takeIf { it > 0 }
        ?: if (source.isAnime) 1 else null
    private var currentEpisodeTitle: String? = request.episodeTitle?.takeIf { it.isNotBlank() }
    private var currentAnimeEpisodeId: String = request.animeEpisodeId.orEmpty()

    private var seasonEpisodes: List<TvEpisode> = emptyList()
    private var totalSeasonsCount: Int? = null
    private var animeEpisodesForTrack: List<AnimeEpisode> = emptyList()
    private var animeItemForCollection: AnimeItem = AnimeItem(anilistId = anilistId, title = initialTitle)

    private val _uiState = MutableStateFlow(
        PlayerUiState(
            title = formatPlayerTitle(
                baseTitle = initialTitle,
                isAnime = source.isAnime,
                season = currentSeasonNumber,
                episode = currentEpisodeNumber,
                episodeTitle = currentEpisodeTitle,
            ),
            baseTitle = initialTitle,
            isLive = source.isLive,
            isSeries = source.isSeries,
            isAnime = source.isAnime,
            supportsServerSwitch = false,
            isResolving = true,
            seasonNumber = currentSeasonNumber,
            episodeNumber = currentEpisodeNumber,
            animeAudioTrack = request.animeAudioTrack,
        ),
    )
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _playerFlow = MutableStateFlow<ExoPlayer?>(null)
    val playerFlow: StateFlow<ExoPlayer?> = _playerFlow.asStateFlow()

    private val autoSkippedSegmentIds = mutableSetOf<String>()
    private var skipSegmentsJob: Job? = null
    private var skipSegmentsLoadedWithDuration: Boolean = false
    private var undoToastJob: Job? = null
    private var autoSkipIntrosAndRecapsEnabled: Boolean = false
    private var autoplayNextEpisodeEnabled: Boolean = true
    private var activeMobileDataSaverCapHeight: Int? = null
    internal val nextEpisodePreloadCache: NextEpisodePreloadCache = NextEpisodePreloadCache()
    private var nextEpisodePreResolveJob: Job? = null
    private var inFlightPreResolveKey: String? = null
    private val effectiveSkipSegmentsRepo: SkipSegmentsRepository
        get() = skipSegmentsRepository ?: SkipSegmentsRepository(mediaHttpClient, moshi)

    @Volatile
    private var activeRequestHeaders: Map<String, String> = emptyMap()

    @Volatile
    internal var lastPreparedStartPositionMs: Long = 0L
        private set
    @Volatile
    internal var lastPreparedHeaders: Map<String, String> = emptyMap()
        private set

    private var resolvedPlayback: ResolvedPlayback? = null
    private var mediaItemForLibrary: MediaItem? = null
    private var activeSubtitleConfigs: List<Media3Item.SubtitleConfiguration> = emptyList()
    private var lastKnownPositionMs: Long = 0L
    private var lastKnownDurationMs: Long = 0L
    private var attemptedFallbackRecovery: Boolean = false
    private var preferredAudioPref: AudioLanguagePreference = AudioLanguagePreference.AUTO
    private var preferredSubtitlePref: SubtitleLanguagePreference = SubtitleLanguagePreference.ENGLISH
    private var excludedProvidersForSession: MutableSet<String> = mutableSetOf()
    private var preferredProviderId: String? = null
    private var appliedInitialAudioTrackPreference: Boolean = false
    private var appliedInitialSubtitleTrackPreference: Boolean = false
    private var explicitVideoTrackSelected: Boolean = false
    private var activeSelectedOnlineSubtitle: ExternalSubtitleTrack? = null
    private val pendingBackupStreams: ArrayDeque<VerifiedBackupStream> = ArrayDeque()
    private val failedStreamUrlsForSession: MutableSet<String> = mutableSetOf()
    private var resumePositionBeforeActiveStreamMs: Long = 0L

    private val reconnectController = NetworkReconnectController()
    private var reconnectJob: Job? = null
    private var bufferingStallWatchdogJob: Job? = null
    private var activeMediaSourceFactory: DefaultMediaSourceFactory? = null
    private val connectivityMonitor = DeviceConnectivityMonitor(
        context = appContext,
        onNetworkBecameAvailable = ::onConnectivityRestored,
    )

    private var uiTickerJob: Job? = null
    private var saveProgressJob: Job? = null
    private var persistProgressJob: Job? = null
    private val progressPersistMutex = Mutex()
    private val progressPersistSeq = AtomicLong(0L)
    private var fallbackSubtitleJob: Job? = null
    private var playerReleasedByStop: Boolean = false

    // Modular Pro-Player Engines (DSP, Zero-Restart Cues, LAN Cast Bridge, Watch Party)
    private val audioDspController = AudioDspController()
    private val lanCastBridge = LanCastHttpBridge()
    private val watchPartyEngine = WatchPartyEngine(httpClient = mediaHttpClient, moshi = moshi)
    private var primaryOverlayCues: List<ParsedSubtitleCue> = emptyList()
    private var secondaryOverlayCues: List<ParsedSubtitleCue> = emptyList()
    private var sleepTimerDeadlineMs: Long? = null
    private var watchPartySyncJob: Job? = null
    private var onlineSubtitleSearchJob: Job? = null
    private var resolvedImdbId: String? = exactId.takeIf { it.startsWith("tt", ignoreCase = true) }

    // On-device EWMA Mirror Health telemetry + post-watch reaction prompt state
    @Volatile
    private var playAttemptStartMs: Long = 0L
    @Volatile
    private var reachedFirstFrameForAttempt: Boolean = false
    @Volatile
    private var midPlaybackRebufferCount: Int = 0
    @Volatile
    private var activeMirrorHostKey: String? = null
    private var postWatchPromptDismissed: Boolean = false
    private var userSwitchedAnimeTrackInSession: Boolean = false

    private val effectiveOnlineSubtitleRepo: OnlineSubtitleSearchRepository?
        get() = onlineSubtitleSearchRepository ?: openSubtitlesClient?.let {
            OnlineSubtitleSearchRepository(
                httpClient = mediaHttpClient,
                openSubtitlesV3Client = it,
                moshi = moshi,
            )
        }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = _playerFlow.value ?: return
            val buffering = playbackState == Player.STATE_BUFFERING
            val rawDuration = player.duration
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (playbackState == Player.STATE_READY &&
                evaluateRuntimeStreamDuration(
                    positionMs = pos,
                    rawDurationMs = rawDuration,
                    isPlayingOrReady = true,
                )
            ) {
                return
            }
            val duration = rawDuration.takeIf { it != C.TIME_UNSET && it > 0L } ?: lastKnownDurationMs
            val buffered = player.bufferedPosition.coerceAtLeast(0L)
            lastKnownDurationMs = duration
            if (playbackState == Player.STATE_READY) {
                bufferingStallWatchdogJob?.cancel()
                reconnectJob?.cancel()
                reconnectController.onPlaybackRecovered()
                if (!reachedFirstFrameForAttempt) {
                    reachedFirstFrameForAttempt = true
                    val rttMs = if (playAttemptStartMs > 0L) {
                        (System.currentTimeMillis() - playAttemptStartMs).coerceAtLeast(1L)
                    } else {
                        800L
                    }
                    activeMirrorHostKey?.let { hostKey ->
                        mirrorHealthScorer?.recordPlaybackSuccess(
                            hostOrProvider = hostKey,
                            startupRttMs = rttMs,
                            rebufferStalls = 0,
                        )
                    }
                }
                if (source.isAnime &&
                    duration > 0L &&
                    !skipSegmentsLoadedWithDuration &&
                    _uiState.value.skipSegments.isEmpty()
                ) {
                    loadSkipSegmentsForActiveEpisode(knownDurationSec = duration / 1_000L)
                }
            } else if (playbackState == Player.STATE_BUFFERING) {
                if (reachedFirstFrameForAttempt) {
                    midPlaybackRebufferCount += 1
                    activeMirrorHostKey?.let { hostKey ->
                        mirrorHealthScorer?.recordRebufferStall(
                            hostOrProvider = hostKey,
                            stallsInSession = midPlaybackRebufferCount,
                        )
                    }
                }
                startBufferingStallWatchdog()
            } else {
                bufferingStallWatchdogJob?.cancel()
            }
            _uiState.update {
                it.copy(
                    isBuffering = buffering,
                    isReconnecting = if (playbackState == Player.STATE_READY) false else it.isReconnecting,
                    reconnectAttempt = if (playbackState == Player.STATE_READY) 0 else it.reconnectAttempt,
                    loadingStatusText = if (playbackState == Player.STATE_READY) null else it.loadingStatusText,
                    durationMs = duration,
                    bufferedPositionMs = buffered,
                    isPlaying = player.isPlaying,
                )
            }
            if (playbackState == Player.STATE_ENDED) {
                persistCurrentProgress(markCompleted = true)
                evaluatePostWatchReactionPrompt(posMs = duration.coerceAtLeast(1L), durationMs = duration.coerceAtLeast(1L))
                if (_uiState.value.sleepTimerOption == SleepTimerOption.END_OF_EPISODE) {
                    player.pause()
                    _uiState.update {
                        it.copy(
                            sleepTimerOption = SleepTimerOption.OFF,
                            sleepTimerRemainingMs = null,
                            snackbarMessage = "Sleep timer paused playback",
                        )
                    }
                } else if (autoplayNextEpisodeEnabled && !_uiState.value.isLive && _uiState.value.hasNextEpisode) {
                    playNextEpisode()
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) {
                startTickers()
            } else {
                persistCurrentProgress()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshEmbeddedTracks(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            AppLogger.w("PlayerViewModel", "ExoPlayer error code=${error.errorCode}", error)
            if (!reachedFirstFrameForAttempt) {
                val elapsedMs = if (playAttemptStartMs > 0L) {
                    (System.currentTimeMillis() - playAttemptStartMs).coerceAtLeast(1L)
                } else {
                    null
                }
                activeMirrorHostKey?.let { hostKey ->
                    mirrorHealthScorer?.recordPlaybackFailure(
                        hostOrProvider = hostKey,
                        timeoutOrRttMs = elapsedMs,
                    )
                }
            }
            val currentPlayback = resolvedPlayback
            if (currentPlayback != null &&
                !currentPlayback.isOfflinePlayback &&
                NetworkReconnectPolicy.isTransientNetworkError(error)
            ) {
                val resumePos = _playerFlow.value?.currentPosition
                    ?.coerceAtLeast(0L)
                    ?.takeIf { it > 0L }
                    ?: lastKnownPositionMs
                lastKnownPositionMs = resumePos
                when (
                    val decision = reconnectController.onTransientError(
                        currentPositionMs = resumePos,
                        isCurrentlyOnline = isNetworkAvailableProvider(),
                    )
                ) {
                    is ReconnectDecision.ScheduleRetry -> {
                        _uiState.update {
                            it.copy(
                                isReconnecting = true,
                                reconnectAttempt = decision.attemptNumber,
                                isBuffering = true,
                                isPlaying = false,
                                error = null,
                            )
                        }
                        reconnectJob?.cancel()
                        if (!decision.waitForConnectivity) {
                            reconnectJob = viewModelScope.launch {
                                delay(decision.delayMs)
                                retryCurrentPlaybackFrom(resumePos)
                            }
                        }
                        return
                    }
                    ReconnectDecision.Exhausted -> {
                        _uiState.update { it.copy(isReconnecting = false, reconnectAttempt = 0) }
                    }
                }
            }
            val recoverableHttp = AnimeHttpDataSourceBuilder.extractRecoverableHttpStatusCode(error)
            if (failoverToNextVerifiedBackupOrRecover(
                    reason = "ExoPlayer error code=${error.errorCode}",
                    httpStatusCode = recoverableHttp,
                )
            ) {
                return
            }
            persistCurrentProgress()
            _uiState.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    isRecoveringStream = false,
                    isReconnecting = false,
                    reconnectAttempt = 0,
                    loadingStatusText = null,
                    error = FriendlyError.PLAYBACK_FAILED,
                )
            }
        }
    }

    internal fun startBufferingStallWatchdog(timeoutMs: Long = BUFFERING_STALL_FAILOVER_MS) {
        val current = resolvedPlayback ?: return
        if (current.isOfflinePlayback || current.isLive) return
        if (_uiState.value.isReconnecting || _uiState.value.error != null) return
        bufferingStallWatchdogJob?.cancel()
        bufferingStallWatchdogJob = viewModelScope.launch {
            delay(timeoutMs)
            val player = _playerFlow.value
            val stillStalled = player == null || player.playbackState == Player.STATE_BUFFERING
            if (stillStalled && _uiState.value.error == null && !_uiState.value.isReconnecting) {
                failoverToNextVerifiedBackupOrRecover(
                    reason = "Buffering stall exceeded ${timeoutMs}ms",
                    httpStatusCode = 504,
                )
            }
        }
    }

    init {
        connectivityMonitor.start()
        if (settingsStore != null) {
            viewModelScope.launch {
                settingsStore.subtitleStyle.collect { style ->
                    _uiState.update { it.copy(subtitleStyle = style) }
                }
            }
            viewModelScope.launch {
                settingsStore.moviesSeriesAudioLanguage.collect { pref ->
                    preferredAudioPref = pref
                }
            }
            viewModelScope.launch {
                settingsStore.preferredSubtitleLanguage.collect { pref ->
                    preferredSubtitlePref = pref
                }
            }
            viewModelScope.launch {
                settingsStore.audioSyncOffsetMs.collect { offsetMs ->
                    val clamped = AudioSyncOffsetHelper.clampOffsetMs(offsetMs)
                    _uiState.update { it.copy(audioSyncOffsetMs = clamped) }
                }
            }
            viewModelScope.launch {
                settingsStore.skipIntroEnabled.collect { enabled ->
                    _uiState.update { it.copy(skipIntroButtonEnabled = enabled) }
                }
            }
            viewModelScope.launch {
                settingsStore.autoSkipIntrosAndRecaps.collect { enabled ->
                    autoSkipIntrosAndRecapsEnabled = enabled
                    _uiState.update { it.copy(autoSkipIntrosAndRecaps = enabled) }
                }
            }
            viewModelScope.launch {
                settingsStore.autoplayNextEpisode.collect { enabled ->
                    autoplayNextEpisodeEnabled = enabled
                }
            }
            viewModelScope.launch {
                combine(
                    settingsStore.mobileDataSaverEnabled,
                    settingsStore.mobileDataSaverMaxQuality,
                    com.example.core.MobileDataSaverPolicy.observeMeteredState(appContext),
                ) { saverEnabled, capHeight, isMetered ->
                    com.example.core.MobileDataSaverPolicy.resolveMaxVideoHeight(
                        dataSaverEnabled = saverEnabled,
                        configuredCapHeight = capHeight,
                        isMeteredOrCellular = isMetered,
                    )
                }.collect { effectiveCap ->
                    val changed = activeMobileDataSaverCapHeight != effectiveCap
                    activeMobileDataSaverCapHeight = effectiveCap
                    if (changed && !explicitVideoTrackSelected) {
                        _playerFlow.value?.let { player ->
                            applyQualityParameters(player, _uiState.value.selectedQuality)
                        }
                        _uiState.update { current ->
                            if (current.selectedQuality == VideoQualityOption.AUTO) {
                                current.copy(
                                    selectedQualityLabel = if (effectiveCap != null) {
                                        "Auto (${effectiveCap}p)"
                                    } else {
                                        "Auto"
                                    },
                                )
                            } else {
                                current
                            }
                        }
                    }
                }
            }
        }
        pipActionController?.let { pipBus ->
            viewModelScope.launch {
                pipBus.commands.collect { cmd ->
                    when (cmd) {
                        PipRemoteCommand.TOGGLE_PLAY_PAUSE -> togglePlayPause()
                        PipRemoteCommand.FORWARD_10S -> seekBy(10_000L)
                    }
                }
            }
        }
        recommendationRepository?.let { recRepo ->
            viewModelScope.launch {
                recRepo.observeReaction(reactionMediaKey()).collect { reaction ->
                    _uiState.update {
                        it.copy(
                            selectedReaction = reaction,
                            showPostWatchReactionPrompt = if (reaction != null) false else it.showPostWatchReactionPrompt,
                        )
                    }
                }
            }
        }
        if (source.isSeries && currentSeasonNumber != null) {
            loadSeasonEpisodeContext(currentSeasonNumber!!)
        } else if (source.isAnime) {
            loadAnimeEpisodeCatalog(_uiState.value.animeAudioTrack)
        }
        observeWatchlistAndLoadWatchMetadata()
        refreshServerStatuses()
        resolveAndPrepare()
    }

    private fun onConnectivityRestored() {
        if (reconnectController.onNetworkAvailable()) {
            val resumePos = reconnectController.pendingResumePositionMs
            reconnectJob?.cancel()
            reconnectJob = viewModelScope.launch {
                retryCurrentPlaybackFrom(resumePos)
            }
        }
    }

    private fun retryCurrentPlaybackFrom(resumePositionMs: Long) {
        val playback = resolvedPlayback ?: return
        val targetPos = if (playback.isLive) 0L else resumePositionMs.coerceAtLeast(0L)
        prepareSingleExoPlayer(
            playback = playback,
            startPositionMs = targetPos,
            playWhenReady = true,
        )
    }

    fun resolveAndPrepare(
        forceRefresh: Boolean = false,
        explicitStartPosMs: Long? = null,
        playWhenReady: Boolean = true,
    ) {
        viewModelScope.launch {
            if (!forceRefresh) {
                attemptedFallbackRecovery = false
                failedStreamUrlsForSession.clear()
            }
            pendingBackupStreams.clear()
            reconnectJob?.cancel()
            reconnectController.reset()
            fallbackSubtitleJob?.cancel()
            resetStreamPlaybackAndSubtitleState(
                startPositionMs = explicitStartPosMs ?: lastKnownPositionMs,
                defaultSubLabel = null,
            )

            if (settingsStore != null) {
                preferredAudioPref = settingsStore.moviesSeriesAudioLanguage.first()
                preferredSubtitlePref = settingsStore.preferredSubtitleLanguage.first()
                if (source.isAnime && !userSwitchedAnimeTrackInSession && currentAnimeEpisodeId.isBlank()) {
                    val savedAnimeMode = settingsStore.animeAudioMode.first()
                    if (savedAnimeMode != _uiState.value.animeAudioTrack) {
                        _uiState.update { it.copy(animeAudioTrack = savedAnimeMode) }
                    }
                }
            }

            val initialStatus = if (request.effectiveStreamUrl.isNullOrBlank()) {
                FINDING_STREAM_STATUS_TEXT
            } else {
                null
            }
            _uiState.update {
                it.copy(
                    isResolving = true,
                    isRecoveringStream = forceRefresh,
                    isReconnecting = false,
                    reconnectAttempt = 0,
                    loadingStatusText = initialStatus,
                    error = null,
                    isOfflineError = false,
                    seasonNumber = currentSeasonNumber,
                    episodeNumber = currentEpisodeNumber,
                    title = formatPlayerTitle(
                        baseTitle = if (source.isAnime) animeItemForCollection.title else (mediaItemForLibrary?.title ?: initialTitle),
                        isAnime = source.isAnime,
                        season = currentSeasonNumber,
                        episode = currentEpisodeNumber,
                        episodeTitle = currentEpisodeTitle,
                    ),
                )
            }

            val directUri = request.effectiveStreamUrl?.trim()?.takeIf { it.isNotBlank() }
            if (directUri != null) {
                val isLocalContent = directUri.startsWith("content://", ignoreCase = true)
                val safeDirect = if (isLocalContent) directUri else UrlSecurity.sanitizeHttpsUrlOrNull(directUri)
                if (safeDirect == null) {
                    _uiState.update {
                        it.copy(
                            isResolving = false,
                            isRecoveringStream = false,
                            isBuffering = false,
                            connectingServerName = null,
                            fallbackTrailerYoutubeId = null,
                            embedWebUrl = null,
                            isOfflineError = false,
                            error = FriendlyError.STREAM_NOT_HTTPS,
                        )
                    }
                    return@launch
                }
                val mime = when {
                    safeDirect.contains(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
                    safeDirect.contains(".mpd", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
                    safeDirect.contains(".mp3", ignoreCase = true) -> MimeTypes.AUDIO_MPEG
                    safeDirect.contains(".aac", ignoreCase = true) -> MimeTypes.AUDIO_AAC
                    else -> MimeTypes.VIDEO_MP4
                }
                val localSubs = request.localSubtitleUri?.takeIf { it.isNotBlank() }?.let { subUri ->
                    listOf(
                        ExternalSubtitleTrack(
                            label = "Local Subtitles",
                            url = subUri,
                            mimeType = if (subUri.endsWith(".vtt", ignoreCase = true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP,
                            language = "en",
                        ),
                    )
                }.orEmpty()
                val combinedSubs = (request.subtitles + localSubs).distinctBy { it.url }
                val isOfflineOrLocal = isLocalContent || request.type == PlaybackType.OFFLINE_DOWNLOAD
                val isLiveDirect = (source.isLive || request.type == PlaybackType.LIVE_TV) && !isOfflineOrLocal
                if (!source.isAnime && mediaItemForLibrary == null) {
                    mediaItemForLibrary = MediaItem(
                        source = source,
                        exactId = exactId,
                        title = initialTitle.ifBlank { exactId },
                        posterUrl = request.posterUrl,
                        durationSeconds = expectedDurationSec,
                    )
                }
                val resumePos = when {
                    isLiveDirect -> 0L
                    explicitStartPosMs != null -> explicitStartPosMs.coerceAtLeast(0L)
                    lastKnownPositionMs > 0L -> lastKnownPositionMs
                    else -> libraryRepository?.getSavedPositionMs(source, exactId) ?: 0L
                }
                val directPlayback = ResolvedPlayback(
                    exactId = exactId,
                    source = source,
                    title = initialTitle.ifBlank { exactId },
                    streamUrl = safeDirect,
                    mimeType = mime,
                    durationSeconds = expectedDurationSec,
                    isLive = isLiveDirect,
                    externalSubtitles = combinedSubs,
                    requestHeaders = request.headers,
                    providerId = when (request.type) {
                        PlaybackType.LOCAL_FILE -> "local_device"
                        PlaybackType.OFFLINE_DOWNLOAD -> "offline_download"
                        PlaybackType.LIVE_TV -> "live_stream"
                        else -> "direct_https"
                    },
                    standaloneAudioUrl = request.standaloneAudioUrl,
                    isOfflinePlayback = isOfflineOrLocal,
                )
                if (!request.posterUrl.isNullOrBlank()) {
                    _uiState.update { it.copy(posterUrl = request.posterUrl) }
                }
                applyResolvedPlayback(
                    playback = directPlayback,
                    startPositionMs = resumePos,
                    playWhenReady = playWhenReady,
                )
                return@launch
            }

            if (source.isAnime) {
                resolveAnimeStream(
                    forceRefresh = forceRefresh,
                    explicitStartPosMs = explicitStartPosMs,
                    playWhenReady = playWhenReady,
                )
            } else {
                resolveMovieOrSeriesStream(
                    forceRefresh = forceRefresh,
                    explicitStartPosMs = explicitStartPosMs,
                    playWhenReady = playWhenReady,
                )
            }
        }
    }

    private suspend fun resolveAnimeStream(
        forceRefresh: Boolean,
        explicitStartPosMs: Long?,
        playWhenReady: Boolean,
    ) {
        val repo = animeRepository
        if (repo == null) {
            _uiState.update { it.copy(isResolving = false, isRecoveringStream = false, error = FriendlyError.STREAM_UNVERIFIED) }
            return
        }

        val epNumber = (currentEpisodeNumber ?: 1).coerceAtLeast(1)
        val audioTrack = _uiState.value.animeAudioTrack

        val targetStartPos = when {
            explicitStartPosMs != null -> explicitStartPosMs.coerceAtLeast(0L)
            lastKnownPositionMs > 0L -> lastKnownPositionMs
            else -> repo.getEpisodeResumePositionMs(anilistId, epNumber)
        }
        lastKnownPositionMs = targetStartPos

        if (!forceRefresh && offlineDownloadRepository != null) {
            val completedOffline = offlineDownloadRepository.getCompletedAnimeDownload(
                anilistId = anilistId,
                episodeId = currentAnimeEpisodeId,
                episodeNumber = epNumber,
            )
            if (completedOffline != null) {
                val offlinePlayback = ResolvedPlayback(
                    exactId = anilistId.toString(),
                    source = MediaSource.ANIME,
                    title = completedOffline.title.ifBlank { animeItemForCollection.title },
                    streamUrl = completedOffline.streamUrl,
                    mimeType = completedOffline.mimeType,
                    durationSeconds = null,
                    isLive = false,
                    externalSubtitles = completedOffline.toExternalSubtitles(),
                    headers = completedOffline.headers,
                    requestHeaders = completedOffline.effectiveHeadersMap(),
                    providerId = "offline_cache",
                    episodeNumber = epNumber,
                    fromCache = true,
                    standaloneAudioUrl = completedOffline.effectiveLocalAudioUri(),
                    standaloneAudioLanguage = completedOffline.audioLanguage,
                    isOfflinePlayback = true,
                )
                if (!completedOffline.effectivePosterModel.isNullOrBlank()) {
                    _uiState.update { it.copy(posterUrl = completedOffline.effectivePosterModel) }
                }
                applyResolvedPlayback(offlinePlayback, startPositionMs = targetStartPos, playWhenReady = playWhenReady)
                return
            }
        }

        val detailsRes = repo.getAnimeDetails(anilistId, forceRefresh = false)
        if (detailsRes is AnimeServiceResult.Success) {
            animeItemForCollection = detailsRes.data
        }

        _uiState.update {
            it.copy(
                loadingStatusText = FINDING_STREAM_STATUS_TEXT,
            )
        }

        when (
            val res = repo.getEpisodeStream(
                anilistId = anilistId,
                episodeNumber = epNumber,
                episodeId = currentAnimeEpisodeId,
                audioTrack = audioTrack,
                forceRefresh = forceRefresh,
                preferredProviderId = preferredProviderId,
                excludeProviderIds = excludedProvidersForSession.toSet(),
            )
        ) {
            is AnimeServiceResult.Failure -> {
                handleUnavailableDirectStream(
                    defaultError = FriendlyError.STREAM_UNVERIFIED,
                )
            }

            is AnimeServiceResult.Success -> {
                val playback = mapAnimeStreamToResolvedPlayback(res.data)
                applyResolvedPlayback(playback, startPositionMs = targetStartPos, playWhenReady = playWhenReady)
                refreshServerStatuses()
            }
        }
    }

    private suspend fun resolveMovieOrSeriesStream(
        forceRefresh: Boolean,
        explicitStartPosMs: Long?,
        playWhenReady: Boolean,
    ) {
        if (mediaItemForLibrary == null) {
            mediaItemForLibrary = catalogRepository?.getCachedItem(source, exactId)
                ?: MediaItem(
                    exactId = exactId,
                    source = source,
                    title = initialTitle.ifBlank { exactId },
                    durationSeconds = expectedDurationSec,
                )
        }

        if (explicitStartPosMs != null) {
            lastKnownPositionMs = explicitStartPosMs.coerceAtLeast(0L)
        } else if (lastKnownPositionMs == 0L && !source.isLive && libraryRepository != null) {
            lastKnownPositionMs = libraryRepository.getSavedPositionMs(
                source = source,
                exactId = exactId,
                seasonNumber = currentSeasonNumber,
                episodeNumber = currentEpisodeNumber,
            )
        }

        if (!forceRefresh && !source.isLive && offlineDownloadRepository != null) {
            val completedOffline = offlineDownloadRepository.getCompletedDownload(
                mediaId = exactId,
                season = currentSeasonNumber,
                episode = currentEpisodeNumber,
            )
            if (completedOffline != null) {
                val offlinePlayback = ResolvedPlayback(
                    source = source,
                    exactId = exactId,
                    title = completedOffline.title.ifBlank { initialTitle },
                    streamUrl = completedOffline.streamUrl,
                    mimeType = completedOffline.mimeType,
                    durationSeconds = expectedDurationSec,
                    isLive = false,
                    externalSubtitles = completedOffline.toExternalSubtitles(),
                    headers = completedOffline.headers,
                    requestHeaders = completedOffline.effectiveHeadersMap(),
                    providerId = "offline_cache",
                    seasonNumber = currentSeasonNumber,
                    episodeNumber = currentEpisodeNumber,
                    fromCache = true,
                    standaloneAudioUrl = completedOffline.effectiveLocalAudioUri(),
                    standaloneAudioLanguage = completedOffline.audioLanguage,
                    isOfflinePlayback = true,
                )
                if (!completedOffline.effectivePosterModel.isNullOrBlank()) {
                    _uiState.update { it.copy(posterUrl = completedOffline.effectivePosterModel) }
                }
                applyResolvedPlayback(offlinePlayback, startPositionMs = lastKnownPositionMs, playWhenReady = playWhenReady)
                return
            }
        }

        val resolver = playbackResolver
        if (resolver == null) {
            handleUnavailableDirectStream(
                defaultError = FriendlyError.STREAM_UNVERIFIED,
            )
            return
        }

        val streamLookupId = if (source.supportsStreamAdapter && !exactId.startsWith("tt", ignoreCase = true)) {
            resolvedImdbId
                ?: resolveImdbIdForSubtitles()?.also { resolvedImdbId = it }
                ?: exactId
        } else {
            exactId
        }

        _uiState.update {
            it.copy(
                loadingStatusText = FINDING_STREAM_STATUS_TEXT,
            )
        }

        when (
            val result = resolver.resolve(
                source = source,
                exactId = streamLookupId,
                expectedDurationSeconds = expectedDurationSec,
                seasonNumber = currentSeasonNumber,
                episodeNumber = currentEpisodeNumber,
                forceRefresh = forceRefresh,
                preferredAudioLanguage = preferredAudioPref,
                preferredProviderId = preferredProviderId,
                excludeProviderIds = excludedProvidersForSession.toSet(),
            )
        ) {
            is PlaybackResolutionResult.Failure -> {
                val friendly = when (result.reason) {
                    PlaybackErrorReason.DURATION_MISMATCH -> FriendlyError.DURATION_MISMATCH
                    PlaybackErrorReason.NON_HTTPS_STREAM -> FriendlyError.STREAM_NOT_HTTPS
                    PlaybackErrorReason.NETWORK_ERROR -> FriendlyError.STREAM_UNVERIFIED
                    else -> FriendlyError.STREAM_UNVERIFIED
                }
                handleUnavailableDirectStream(
                    defaultError = friendly,
                )
            }

            is PlaybackResolutionResult.Success -> {
                val normalizedPlayback = if (result.playback.exactId.equals(streamLookupId, ignoreCase = true)) {
                    result.playback.copy(exactId = exactId)
                } else {
                    result.playback
                }
                applyResolvedPlayback(
                    playback = normalizedPlayback,
                    startPositionMs = lastKnownPositionMs,
                    playWhenReady = playWhenReady,
                )
                refreshServerStatuses()
                fetchFallbackSubtitlesIfNeeded(normalizedPlayback)
            }
        }
    }

    /**
     * When all configured stream servers fail for a movie or episode, shows a clean in-player error
     * state with Retry and Go Back actions. Never silently redirects to a YouTube trailer
     * (trailers stay strictly behind the dedicated "Watch Trailer" button on detail screens).
     */
    private suspend fun handleUnavailableDirectStream(
        defaultError: FriendlyError,
    ) {
        val offline = !isNetworkAvailableProvider()
        val effectiveError = when {
            offline -> FriendlyError.NETWORK
            defaultError == FriendlyError.NETWORK -> FriendlyError.STREAM_UNVERIFIED
            else -> defaultError
        }
        _playerFlow.value?.pause()

        _uiState.update {
            it.copy(
                isResolving = false,
                isRecoveringStream = false,
                isReconnecting = false,
                reconnectAttempt = 0,
                loadingStatusText = null,
                isBuffering = false,
                isPlaying = false,
                connectingServerName = null,
                fallbackTrailerYoutubeId = null,
                embedWebUrl = null,
                isOfflineError = offline,
                error = effectiveError,
            )
        }
        refreshServerStatuses()
    }

    private fun mapAnimeStreamToResolvedPlayback(stream: AnimeResolvedStream): ResolvedPlayback {
        val lower = stream.primaryUrl.lowercase()
        val mimeType = when {
            lower.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
            lower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> MimeTypes.VIDEO_MP4
        }
        val headersMap = stream.headers.toRequestProperties()
        val providerQualities = stream.sources.mapNotNull { src ->
            val height = Regex("""(\d{3,4})p""").find(src.quality.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull()
            val qMime = when {
                src.isM3u8 || src.url.contains(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
                src.url.contains(".mpd", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
                else -> MimeTypes.VIDEO_MP4
            }
            StreamQualityOption(
                label = src.quality.ifBlank { height?.let { "${it}p" } ?: "Auto" },
                resolutionHeight = height,
                streamUrl = src.url,
                mimeType = qMime,
                headers = stream.headers,
                requestHeaders = headersMap,
            )
        }.distinctBy { it.streamUrl }

        val audioVariants = stream.availableAudioVariants.map { v ->
            StreamAudioVariant(
                id = v.id,
                label = v.label,
                languageCode = v.languageCode,
                streamUrl = v.streamUrl,
                mimeType = if (v.streamUrl.contains(".m3u8", ignoreCase = true)) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP4,
                headers = v.headers,
                requestHeaders = v.headers.toRequestProperties(),
            )
        }

        val subs = stream.subtitles.map { sub ->
            ExternalSubtitleTrack(
                label = sub.label.ifBlank { sub.lang },
                url = sub.url,
                mimeType = sub.mimeType,
                language = sub.lang,
            )
        }

        val mappedBackups = stream.verifiedBackups.map { b ->
            val bMime = when {
                b.isM3u8 || b.streamUrl.contains(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
                b.streamUrl.contains(".mpd", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
                else -> MimeTypes.VIDEO_MP4
            }
            VerifiedBackupStream(
                streamUrl = b.streamUrl,
                mimeType = bMime,
                headers = b.headers,
                requestHeaders = b.headers.toRequestProperties(),
                providerId = b.providerId,
                label = b.quality,
                latencyMs = b.latencyMs,
                subtitles = b.subtitles.map { sub ->
                    ExternalSubtitleTrack(
                        label = sub.label.ifBlank { sub.lang },
                        url = sub.url,
                        mimeType = sub.mimeType,
                        language = sub.lang,
                    )
                },
                standaloneAudioUrl = b.standaloneAudioUrl,
                standaloneAudioLanguage = b.standaloneAudioLanguage,
                audioLanguages = b.audioLanguages,
            )
        }

        return ResolvedPlayback(
            exactId = stream.anilistId.toString(),
            source = MediaSource.ANIME,
            title = animeItemForCollection.title,
            streamUrl = stream.primaryUrl,
            mimeType = mimeType,
            durationSeconds = null,
            isLive = false,
            externalSubtitles = subs,
            headers = stream.headers,
            requestHeaders = headersMap,
            providerId = stream.providerId,
            episodeNumber = stream.episodeNumber,
            fromCache = false,
            availableAudioVariants = audioVariants,
            availableServers = stream.availableServers,
            availableQualities = providerQualities,
            verifiedBackups = mappedBackups,
            standaloneAudioUrl = stream.standaloneAudioUrl,
            standaloneAudioLanguage = stream.standaloneAudioLanguage,
            audioLanguages = stream.audioLanguages,
        )
    }

    private fun resetStreamPlaybackAndSubtitleState(
        startPositionMs: Long,
        defaultSubLabel: String?,
    ) {
        lastKnownDurationMs = 0L
        primaryOverlayCues = emptyList()
        secondaryOverlayCues = emptyList()
        activeSelectedOnlineSubtitle = null
        appliedInitialAudioTrackPreference = false
        appliedInitialSubtitleTrackPreference = false
        _uiState.update {
            it.copy(
                currentPositionMs = startPositionMs.coerceAtLeast(0L),
                bufferedPositionMs = 0L,
                durationMs = 0L,
                embeddedSubtitles = emptyList(),
                selectedSubtitleLabel = defaultSubLabel,
                primaryOverlayCueText = null,
                secondarySubtitleLabel = null,
                secondaryOverlayCueText = null,
                localSubtitleName = null,
                subtitleOffsetMs = 0L,
            )
        }
    }

    internal fun failoverToNextVerifiedBackupOrRecover(
        reason: String,
        httpStatusCode: Int? = null,
        discardBrokenPosition: Boolean = false,
    ): Boolean {
        val current = resolvedPlayback ?: return false
        if (current.isOfflinePlayback) return false

        failedStreamUrlsForSession.add(current.streamUrl)
        activeMirrorHostKey?.let { hostKey ->
            mirrorHealthScorer?.recordPlaybackFailure(hostOrProvider = hostKey)
        }

        val targetPos = if (current.isLive) {
            0L
        } else if (discardBrokenPosition) {
            resumePositionBeforeActiveStreamMs.coerceAtLeast(0L)
        } else {
            _playerFlow.value?.currentPosition?.coerceAtLeast(0L)?.takeIf { it > 0L } ?: lastKnownPositionMs
        }
        lastKnownPositionMs = targetPos

        while (pendingBackupStreams.isNotEmpty()) {
            val backup = pendingBackupStreams.removeFirst()
            if (backup.streamUrl in failedStreamUrlsForSession) continue
            if (UrlSecurity.sanitizeHttpsUrlOrNull(backup.streamUrl) == null) continue

            AppLogger.w("PlayerViewModel", "Silent failover ($reason) -> ${backup.providerId}")
            val backupSubs = backup.subtitles.ifEmpty { current.externalSubtitles }
            val nextPlayback = current.copy(
                streamUrl = backup.streamUrl,
                mimeType = backup.mimeType,
                externalSubtitles = backupSubs,
                headers = backup.headers,
                requestHeaders = backup.effectiveHeadersMap(),
                providerId = backup.providerId,
                fromCache = false,
                standaloneAudioUrl = backup.standaloneAudioUrl,
                standaloneAudioLanguage = backup.standaloneAudioLanguage,
                audioLanguages = backup.audioLanguages.ifEmpty { current.audioLanguages },
            )
            bufferingStallWatchdogJob?.cancel()
            reconnectJob?.cancel()
            reconnectController.reset()
            showTransientMessage(SWITCHING_BACKUP_STREAM_TOAST)
            applyResolvedPlayback(
                playback = nextPlayback,
                startPositionMs = targetPos,
                playWhenReady = true,
                isFailover = true,
            )
            return true
        }

        if (source.supportsStreamAdapter && !attemptedFallbackRecovery) {
            attemptHttpErrorRecovery(httpStatusCode ?: 503)
            return true
        }
        return false
    }

    internal fun evaluateRuntimeStreamDuration(
        positionMs: Long,
        rawDurationMs: Long,
        isPlayingOrReady: Boolean,
    ): Boolean {
        val current = resolvedPlayback ?: return false
        if (current.isLive || current.isOfflinePlayback) return false

        val hasZeroOrUnsetDuration = rawDurationMs == C.TIME_UNSET || rawDurationMs <= 0L
        if (isPlayingOrReady && positionMs >= ZERO_DURATION_GUARD_MIN_POSITION_MS && hasZeroOrUnsetDuration) {
            return failoverToNextVerifiedBackupOrRecover(
                reason = "Zero/unset duration while playing (pos=${positionMs}ms)",
                discardBrokenPosition = true,
            )
        }

        if (!hasZeroOrUnsetDuration) {
            val actualDurationSec = rawDurationMs / 1_000L
            val expectedSec = current.durationSeconds
                ?: expectedDurationSec
                ?: when {
                    source.isMovie -> 3_600L
                    source.isSeries || source.isAnime -> 1_200L
                    else -> null
                }
            if (StreamContentFilter.isPlaceholderDuration(actualDurationSec, expectedSec, isLive = false)) {
                return failoverToNextVerifiedBackupOrRecover(
                    reason = "Short placeholder/promo stream (${actualDurationSec}s vs expected ${expectedSec}s)",
                    discardBrokenPosition = true,
                )
            }
        }
        return false
    }

    internal fun applyResolvedPlayback(
        playback: ResolvedPlayback,
        startPositionMs: Long,
        playWhenReady: Boolean = true,
        isFailover: Boolean = false,
    ) {
        // Strict exact-ID enforcement: never play a stream resolved for a different title.
        if (playback.exactId.isNotBlank() && !playback.exactId.equals(exactId, ignoreCase = true)) {
            _uiState.update {
                it.copy(
                    isResolving = false,
                    isRecoveringStream = false,
                    isBuffering = false,
                    isPlaying = false,
                    loadingStatusText = null,
                    fallbackTrailerYoutubeId = null,
                    embedWebUrl = null,
                    error = FriendlyError.STREAM_UNVERIFIED,
                )
            }
            return
        }

        // Strict URL scheme enforcement: allow only content:// (user-picked local) or verified https://.
        val rawUrl = playback.streamUrl.trim()
        val isAllowedScheme = rawUrl.startsWith("content://", ignoreCase = true) ||
            UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) != null
        if (!isAllowedScheme) {
            _uiState.update {
                it.copy(
                    isResolving = false,
                    isRecoveringStream = false,
                    isBuffering = false,
                    isPlaying = false,
                    loadingStatusText = null,
                    fallbackTrailerYoutubeId = null,
                    embedWebUrl = null,
                    error = FriendlyError.STREAM_NOT_HTTPS,
                )
            }
            return
        }

        if (!isFailover) {
            pendingBackupStreams.clear()
            playback.verifiedBackups
                .filter { b ->
                    !b.streamUrl.equals(playback.streamUrl, ignoreCase = true) &&
                        b.streamUrl !in failedStreamUrlsForSession
                }
                .forEach { pendingBackupStreams.addLast(it) }
            resumePositionBeforeActiveStreamMs = startPositionMs.coerceAtLeast(0L)
        }

        resolvedPlayback = playback
        val displayTitle = if (source.isAnime) {
            animeItemForCollection.title.ifBlank { initialTitle }
        } else {
            mediaItemForLibrary?.title?.takeIf { it.isNotBlank() }
                ?: initialTitle.takeIf { it.isNotBlank() }
                ?: playback.title
        }
        if (!source.isAnime) {
            mediaItemForLibrary = (mediaItemForLibrary ?: MediaItem(
                source = source,
                exactId = exactId,
                title = displayTitle,
                posterUrl = request.posterUrl,
            )).copy(
                title = displayTitle,
                durationSeconds = playback.durationSeconds ?: expectedDurationSec,
            )
        }

        activeSubtitleConfigs = AnimeHttpDataSourceBuilder.buildSubtitleConfigurations(
            subtitles = playback.externalSubtitles.map { sub ->
                AnimeSubtitleTrack(
                    url = sub.url,
                    lang = sub.language ?: sub.label,
                    label = sub.label,
                    mimeType = sub.mimeType,
                )
            },
            trustedLocalDir = AnimeHttpDataSourceBuilder.trustedSubtitlesDir(appContext),
            extraTrustedDirs = listOf(AnimeHttpDataSourceBuilder.legacySubtitlesDir(appContext)),
        )

        val defaultEnglishLabel = playback.externalSubtitles.firstOrNull { sub ->
            preferredSubtitlePref.matchesLanguage(sub.language) ||
                preferredSubtitlePref.matchesLanguage(sub.label) ||
                sub.language.equals("en", ignoreCase = true) ||
                sub.label.contains("english", ignoreCase = true)
        }?.label

        val matchingProviderQuality = playback.availableQualities.firstOrNull { it.streamUrl == playback.streamUrl }

        val activeDisplayName = when (source) {
            MediaSource.ARCHIVE_MOVIE -> "Archive.org Direct"
            MediaSource.IPTV_CHANNEL -> "Live TV"
            else -> _uiState.value.serverStatuses
                .firstOrNull { it.id.equals(playback.providerId, ignoreCase = true) }
                ?.displayName
                ?: "Auto"
        }

        skipSegmentsJob?.cancel()
        skipSegmentsLoadedWithDuration = false
        autoSkippedSegmentIds.clear()
        nextEpisodePreResolveJob?.cancel()
        inFlightPreResolveKey = null

        // Completely reset duration, buffered timeline, subtitle cues, and selected subtitle state
        // before attaching the new stream so stale values (e.g. 18:05 / 00:00) never bleed over.
        resetStreamPlaybackAndSubtitleState(
            startPositionMs = startPositionMs,
            defaultSubLabel = defaultEnglishLabel,
        )

        prepareSingleExoPlayer(
            playback = playback,
            startPositionMs = startPositionMs,
            playWhenReady = playWhenReady,
        )

        _uiState.update {
            it.copy(
                title = formatPlayerTitle(
                    baseTitle = displayTitle,
                    isAnime = source.isAnime,
                    season = currentSeasonNumber,
                    episode = currentEpisodeNumber,
                    episodeTitle = currentEpisodeTitle,
                ),
                isLive = playback.isLive,
                providerId = playback.providerId,
                activeServerDisplayName = activeDisplayName,
                availableServers = playback.availableServers,
                audioVariants = playback.availableAudioVariants,
                activeAudioVariantId = playback.activeAudioVariantId,
                providerQualities = playback.availableQualities,
                activeProviderQualityUrl = matchingProviderQuality?.streamUrl?.takeIf { playback.availableQualities.size > 1 },
                isResolving = false,
                isRecoveringStream = false,
                isReconnecting = false,
                reconnectAttempt = 0,
                loadingStatusText = null,
                connectingServerName = null,
                fallbackTrailerYoutubeId = null,
                embedWebUrl = null,
                skipSegments = emptyList(),
                autoSkipUndoToast = null,
                nextEpisodePreResolved = false,
                isOfflineError = false,
                currentPositionMs = startPositionMs,
                bufferedPositionMs = 0L,
                durationMs = 0L,
                error = null,
                externalSubtitles = playback.externalSubtitles,
                selectedSubtitleLabel = defaultEnglishLabel,
                activeStreamUrl = playback.streamUrl,
            )
        }
        if (source.isAnime) {
            updateNextAnimeEpisodeIndicator()
        } else if (source.isSeries) {
            updateNextEpisodeState()
        }
        loadSkipSegmentsForActiveEpisode(
            knownDurationSec = playback.durationSeconds
                ?: expectedDurationSec
                ?: (lastKnownDurationMs / 1_000L).takeIf { it > 0L }
                ?: 0L,
        )
    }

    /**
     * Automatically queries keyless Stremio OpenSubtitles v3 (and any Stremio subtitle-capable addons)
     * when a Movie or TV Series stream returns no external subtitles or lacks the user's preferred language.
     */
    private fun fetchFallbackSubtitlesIfNeeded(playback: ResolvedPlayback) {
        if (playback.isLive || playback.isOfflinePlayback || source.isAnime) return
        if (openSubtitlesClient == null && stremioAddonProvidersSupplier == null) return
        val subPref = preferredSubtitlePref
        val alreadyHasPreferred = playback.externalSubtitles.isNotEmpty() &&
            (
                subPref == SubtitleLanguagePreference.OFF ||
                    playback.externalSubtitles.any {
                        subPref.matchesLanguage(it.language) || subPref.matchesLanguage(it.label)
                    }
                )
        if (alreadyHasPreferred) return

        fallbackSubtitleJob?.cancel()
        fallbackSubtitleJob = viewModelScope.launch {
            _uiState.update { it.copy(isFetchingFallbackSubtitles = true) }
            try {
                val imdbId = resolveImdbIdForSubtitles()
                if (imdbId.isNullOrBlank()) return@launch

                val discovered = mutableListOf<ExternalSubtitleTrack>()
                openSubtitlesClient?.let { client ->
                    discovered += client.fetchSubtitles(
                        isSeries = source.isSeries,
                        imdbId = imdbId,
                        seasonNumber = currentSeasonNumber,
                        episodeNumber = currentEpisodeNumber,
                    )
                }
                stremioAddonProvidersSupplier?.invoke().orEmpty().forEach { addon ->
                    discovered += addon.fetchSubtitles(
                        isSeries = source.isSeries,
                        imdbOrContentId = imdbId,
                        seasonNumber = currentSeasonNumber,
                        episodeNumber = currentEpisodeNumber,
                    )
                }

                val currentPlayback = resolvedPlayback ?: return@launch
                val existingUrls = currentPlayback.externalSubtitles.map { it.url }.toSet()
                val freshTracks = discovered.filter { it.url !in existingUrls }.distinctBy { it.url }
                if (freshTracks.isEmpty()) return@launch

                val merged = (currentPlayback.externalSubtitles + freshTracks).distinctBy { it.url }
                val updatedPlayback = currentPlayback.copy(externalSubtitles = merged)
                resolvedPlayback = updatedPlayback
                activeSubtitleConfigs = AnimeHttpDataSourceBuilder.buildSubtitleConfigurations(
                    subtitles = merged.map { sub ->
                        AnimeSubtitleTrack(
                            url = sub.url,
                            lang = sub.language ?: sub.label,
                            label = sub.label,
                            mimeType = sub.mimeType,
                        )
                    },
                    trustedLocalDir = AnimeHttpDataSourceBuilder.trustedSubtitlesDir(appContext),
                    extraTrustedDirs = listOf(AnimeHttpDataSourceBuilder.legacySubtitlesDir(appContext)),
                )
                _uiState.update { it.copy(externalSubtitles = merged) }
                reattachCurrentMediaPreservingPosition(enableSubtitles = subPref != SubtitleLanguagePreference.OFF)
            } catch (e: Exception) {
                AppLogger.w("PlayerViewModel", "OpenSubtitles v3 fallback skipped", e)
            } finally {
                _uiState.update { it.copy(isFetchingFallbackSubtitles = false) }
            }
        }
    }

    private suspend fun resolveImdbIdForSubtitles(): String? {
        if (exactId.startsWith("tt", ignoreCase = true)) return exactId
        val detailsRes = catalogRepository?.getDetails(source, exactId)
        return (detailsRes as? RepoResult.Success)?.data?.imdbId?.takeIf { it.startsWith("tt", ignoreCase = true) }
    }

    internal fun attemptHttpErrorRecovery(statusCode: Int) {
        val failedProvider = resolvedPlayback?.providerId.orEmpty()
        val resumePos = _playerFlow.value?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        lastKnownPositionMs = resumePos

        attemptedFallbackRecovery = true
        if (failedProvider.isNotBlank() && !failedProvider.equals("offline_cache", ignoreCase = true)) {
            excludedProvidersForSession.add(failedProvider)
        }

        AppLogger.w("PlayerViewModel", "HTTP $statusCode on stream ($failedProvider); failing over to remaining providers")
        viewModelScope.launch {
            _uiState.update { it.copy(isRecoveringStream = true, isBuffering = true, error = null) }
            if (source.isAnime && animeRepository != null) {
                animeRepository.recordPlaybackFailure(
                    providerId = failedProvider,
                    httpStatus = statusCode,
                )
                val recovered = animeRepository.getEpisodeStream(
                    anilistId = anilistId,
                    episodeNumber = (currentEpisodeNumber ?: 1).coerceAtLeast(1),
                    episodeId = currentAnimeEpisodeId,
                    audioTrack = _uiState.value.animeAudioTrack,
                    forceRefresh = true,
                    excludeProviderIds = excludedProvidersForSession.toSet(),
                )
                when (recovered) {
                    is AnimeServiceResult.Success -> {
                        applyResolvedPlayback(
                            playback = mapAnimeStreamToResolvedPlayback(recovered.data),
                            startPositionMs = resumePos,
                            playWhenReady = true,
                        )
                        refreshServerStatuses()
                    }
                    is AnimeServiceResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                isRecoveringStream = false,
                                isBuffering = false,
                                isPlaying = false,
                                error = FriendlyError.PLAYBACK_FAILED,
                            )
                        }
                    }
                }
            } else if (playbackResolver != null) {
                playbackResolver.recordPlaybackFailure(
                    providerId = failedProvider,
                    httpStatus = statusCode,
                )
                val streamLookupId = if (source.supportsStreamAdapter && !exactId.startsWith("tt", ignoreCase = true)) {
                    resolvedImdbId
                        ?: resolveImdbIdForSubtitles()?.also { resolvedImdbId = it }
                        ?: exactId
                } else {
                    exactId
                }
                val recovered = playbackResolver.resolve(
                    source = source,
                    exactId = streamLookupId,
                    expectedDurationSeconds = expectedDurationSec,
                    seasonNumber = currentSeasonNumber,
                    episodeNumber = currentEpisodeNumber,
                    forceRefresh = true,
                    preferredAudioLanguage = preferredAudioPref,
                    excludeProviderIds = excludedProvidersForSession.toSet(),
                )
                when (recovered) {
                    is PlaybackResolutionResult.Success -> {
                        val normalized = if (recovered.playback.exactId.equals(streamLookupId, ignoreCase = true)) {
                            recovered.playback.copy(exactId = exactId)
                        } else {
                            recovered.playback
                        }
                        applyResolvedPlayback(normalized, startPositionMs = resumePos, playWhenReady = true)
                        refreshServerStatuses()
                    }
                    is PlaybackResolutionResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                isRecoveringStream = false,
                                isBuffering = false,
                                isPlaying = false,
                                error = FriendlyError.PLAYBACK_FAILED,
                            )
                        }
                    }
                }
            }
        }
    }

    fun refreshServerStatuses() {
        viewModelScope.launch {
            val activePlayback = resolvedPlayback
            val activeId = activePlayback?.providerId ?: _uiState.value.providerId
            val statuses = when (source) {
                MediaSource.ARCHIVE_MOVIE -> listOf(
                    ServerStatusItem(
                        id = "archive_direct",
                        displayName = "Archive.org Direct",
                        health = ServerHealthBadge.ACTIVE,
                        isActive = true,
                    ),
                )

                MediaSource.IPTV_CHANNEL -> listOf(
                    ServerStatusItem(
                        id = "live_tv",
                        displayName = "Live TV",
                        health = ServerHealthBadge.ACTIVE,
                        isActive = true,
                    ),
                )

                else -> {
                    val configuredProviders = if (source.isAnime) {
                        animeRepository?.getServerStatuses(activeProviderId = activeId).orEmpty()
                    } else {
                        playbackResolver?.getServerStatuses(activeProviderId = activeId).orEmpty()
                    }
                    val resolvedMirrors = activePlayback?.availableQualities.orEmpty()
                    if (resolvedMirrors.isNotEmpty()) {
                        buildList {
                            resolvedMirrors.forEachIndexed { idx, mirror ->
                                val qualityTag = mirror.resolutionHeight?.let {
                                    if (it >= 2160) "4K" else "${it}p"
                                } ?: mirror.label.ifBlank { "HD" }
                                val isSelectedMirror = mirror.streamUrl == activePlayback?.streamUrl
                                add(
                                    ServerStatusItem(
                                        id = "$MIRROR_SERVER_PREFIX${mirror.streamUrl}",
                                        displayName = "Server ${idx + 1} • $qualityTag",
                                        health = if (isSelectedMirror) ServerHealthBadge.ACTIVE else ServerHealthBadge.AVAILABLE,
                                        isActive = isSelectedMirror,
                                    ),
                                )
                            }
                            val backupProviders = configuredProviders.filterNot {
                                !activeId.isNullOrBlank() && it.id.equals(activeId, ignoreCase = true)
                            }
                            backupProviders.forEach { backup ->
                                val nextIndex = size + 1
                                add(
                                    backup.copy(
                                        displayName = "Server $nextIndex • Backup",
                                        isActive = false,
                                    ),
                                )
                            }
                        }
                    } else {
                        configuredProviders
                    }
                }
            }
            val activeLabel = statuses.firstOrNull { it.isActive }?.displayName
                ?: when (source) {
                    MediaSource.ARCHIVE_MOVIE -> "Archive.org Direct"
                    MediaSource.IPTV_CHANNEL -> "Live TV"
                    else -> _uiState.value.activeServerDisplayName
                }
            _uiState.update {
                it.copy(
                    serverStatuses = statuses,
                    activeServerDisplayName = activeLabel,
                    availableServers = statuses.map { s -> s.id }.ifEmpty { resolvedPlayback?.availableServers.orEmpty() },
                )
            }
        }
    }

    /**
     * Seamless server switch: switches directly to a live resolved mirror URL (preserving exact position)
     * or routes to another configured provider server with a smooth loading indicator.
     */
    fun switchServer(targetProviderId: String? = null, displayName: String? = null) {
        if (targetProviderId != null && targetProviderId.startsWith(MIRROR_SERVER_PREFIX)) {
            val targetUrl = targetProviderId.removePrefix(MIRROR_SERVER_PREFIX)
            val mirrorOption = resolvedPlayback?.availableQualities?.firstOrNull { it.streamUrl == targetUrl }
            if (mirrorOption != null) {
                selectProviderQuality(mirrorOption)
                if (!displayName.isNullOrBlank()) {
                    _uiState.update { it.copy(activeServerDisplayName = displayName) }
                }
                refreshServerStatuses()
                return
            }
        }

        val resumePos = _playerFlow.value?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        lastKnownPositionMs = resumePos
        val isDirectBuiltin = source == MediaSource.ARCHIVE_MOVIE || source == MediaSource.IPTV_CHANNEL
        if (!isDirectBuiltin) {
            if (targetProviderId != null) {
                playbackResolver?.resetServerCircuit(targetProviderId)
                animeRepository?.resetServerCircuit(targetProviderId)
                preferredProviderId = targetProviderId
                excludedProvidersForSession.remove(targetProviderId)
            } else {
                preferredProviderId = null
                resolvedPlayback?.providerId?.let { excludedProvidersForSession.add(it) }
                if (excludedProvidersForSession.size >= (_uiState.value.availableServers.size.coerceAtLeast(2))) {
                    excludedProvidersForSession.clear()
                }
            }
        }
        val label = displayName
            ?: _uiState.value.serverStatuses.firstOrNull { it.id == targetProviderId }?.displayName
            ?: when (source) {
                MediaSource.ARCHIVE_MOVIE -> "Archive.org Direct"
                MediaSource.IPTV_CHANNEL -> "Live TV"
                else -> "Auto"
            }
        _uiState.update {
            it.copy(
                connectingServerName = label,
                error = null,
                isOfflineError = false,
            )
        }
        attemptedFallbackRecovery = false
        resolveAndPrepare(forceRefresh = true, explicitStartPosMs = resumePos)
    }

    /**
     * Switches Anime SUB <-> DUB mid-episode while preserving exact playback position and playWhenReady.
     */
    fun switchAnimeAudioTrack(track: AnimeAudioTrack) {
        if (!source.isAnime) return
        if (_uiState.value.animeAudioTrack == track && _uiState.value.error == null) return
        val exactPos = _playerFlow.value?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        val shouldAutoPlay = _playerFlow.value?.playWhenReady ?: true
        lastKnownPositionMs = exactPos
        attemptedFallbackRecovery = false
        userSwitchedAnimeTrackInSession = true

        viewModelScope.launch {
            settingsStore?.saveAnimeAudioMode(track)
            _uiState.update {
                it.copy(
                    animeAudioTrack = track,
                    isResolving = true,
                    error = null,
                    currentPositionMs = exactPos,
                )
            }
            val epRes = animeRepository?.getEpisodes(anilistId, track)
            if (epRes is AnimeServiceResult.Success) {
                animeEpisodesForTrack = epRes.data
                _uiState.update { it.copy(animeEpisodes = animeEpisodesForTrack) }
                updateNextAnimeEpisodeIndicator()
                val matchingEp = epRes.data.firstOrNull { it.number == (currentEpisodeNumber ?: 1) }
                if (matchingEp != null) {
                    currentAnimeEpisodeId = matchingEp.episodeId
                }
            }
            resolveAnimeStream(
                forceRefresh = false,
                explicitStartPosMs = exactPos,
                playWhenReady = shouldAutoPlay,
            )
        }
    }

    /**
     * Switches to a dubbed/original audio variant URL from the stream provider while preserving exact playback position.
     */
    fun selectAudioVariant(variant: StreamAudioVariant) {
        val current = resolvedPlayback ?: return
        if (current.activeAudioVariantId == variant.id && current.streamUrl == variant.streamUrl) return
        val exactPos = _playerFlow.value?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        val wasPlaying = _playerFlow.value?.playWhenReady ?: true
        lastKnownPositionMs = exactPos

        if (source.isAnime) {
            val mappedTrack = when (AudioLanguagePreference.fromCodeOrDefault(variant.languageCode)) {
                AudioLanguagePreference.ENGLISH -> AnimeAudioTrack.DUB
                AudioLanguagePreference.HINDI -> AnimeAudioTrack.HINDI
                AudioLanguagePreference.JAPANESE -> AnimeAudioTrack.SUB
                else -> if (
                    variant.label.contains("Hindi", ignoreCase = true) ||
                    variant.languageCode.equals("hin", ignoreCase = true)
                ) {
                    AnimeAudioTrack.HINDI
                } else if (
                    variant.label.contains("sub", ignoreCase = true) ||
                    variant.label.contains("original", ignoreCase = true) ||
                    variant.id.contains("sub", ignoreCase = true)
                ) {
                    AnimeAudioTrack.SUB
                } else {
                    AnimeAudioTrack.DUB
                }
            }
            _uiState.update { it.copy(animeAudioTrack = mappedTrack) }
            viewModelScope.launch { settingsStore?.saveAnimeAudioMode(mappedTrack) }
        } else {
            val matchingPref = AudioLanguagePreference.fromCodeOrDefault(variant.languageCode)
            preferredAudioPref = matchingPref
            viewModelScope.launch { settingsStore?.saveMoviesSeriesAudioLanguage(matchingPref) }
        }

        val effectiveHeaders = if (variant.effectiveHeadersMap().isNotEmpty()) variant.headers else current.headers
        val effectiveMap = if (variant.effectiveHeadersMap().isNotEmpty()) {
            variant.effectiveHeadersMap()
        } else {
            current.effectiveHeadersMap()
        }
        val updated = current.copy(
            streamUrl = variant.streamUrl,
            mimeType = variant.mimeType,
            headers = effectiveHeaders,
            requestHeaders = effectiveMap,
            externalSubtitles = (variant.subtitles + current.externalSubtitles).distinctBy { it.url },
            activeAudioVariantId = variant.id,
        )
        applyResolvedPlayback(updated, startPositionMs = exactPos, playWhenReady = wasPlaying)
    }

    /**
     * Switches embedded C.TRACK_TYPE_AUDIO track inside an HLS/DASH/MKV multi-audio stream without reloading.
     */
    fun selectEmbeddedAudioTrack(option: EmbeddedAudioOption) {
        val player = _playerFlow.value ?: return
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        val matchingPref = AudioLanguagePreference.fromCodeOrDefault(option.languageCode)
        if (option.languageCode != null && !source.isAnime) {
            preferredAudioPref = matchingPref
            viewModelScope.launch { settingsStore?.saveMoviesSeriesAudioLanguage(matchingPref) }
        }
    }

    /**
     * Clears explicit video quality constraints/overrides and returns to ExoPlayer ABR ("Auto").
     */
    fun selectAutoQuality() {
        explicitVideoTrackSelected = false
        val cap = activeMobileDataSaverCapHeight
        _uiState.update {
            it.copy(
                selectedQuality = VideoQualityOption.AUTO,
                selectedQualityLabel = if (cap != null) "Auto (${cap}p)" else "Auto",
                activeProviderQualityUrl = null,
            )
        }
        val player = _playerFlow.value ?: return
        applyQualityParameters(player, VideoQualityOption.AUTO)
    }

    /**
     * Selects a real HLS/DASH video height track exposed by ExoPlayer (`player.currentTracks`) without reloading.
     */
    fun selectEmbeddedVideoQuality(option: EmbeddedVideoQualityOption) {
        explicitVideoTrackSelected = true
        _uiState.update {
            it.copy(
                selectedQuality = VideoQualityOption.AUTO,
                selectedQualityLabel = "${option.height}p",
            )
        }
        val player = _playerFlow.value ?: return
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearVideoSizeConstraints()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
    }

    /**
     * Fallback video size constraint tier (when manifest tracks aren't parsed yet or user picks a tier cap).
     */
    fun selectVideoQuality(option: VideoQualityOption) {
        if (option == VideoQualityOption.AUTO) {
            selectAutoQuality()
            return
        }
        explicitVideoTrackSelected = true
        _uiState.update {
            it.copy(
                selectedQuality = option,
                selectedQualityLabel = option.label.substringBefore(" "),
            )
        }
        val player = _playerFlow.value ?: return
        applyQualityParameters(player, option)
    }

    /**
     * Switches to a provider-level direct stream quality variant (JS Plugins / Stremio / MovieBox)
     * while preserving exact playback position, playWhenReady, and per-stream HTTP headers.
     */
    fun selectProviderQuality(quality: StreamQualityOption) {
        val current = resolvedPlayback ?: return
        if (current.streamUrl == quality.streamUrl) {
            _uiState.update {
                it.copy(
                    selectedQualityLabel = quality.resolutionHeight?.let { h -> "${h}p" } ?: quality.label,
                    activeProviderQualityUrl = quality.streamUrl,
                )
            }
            return
        }
        val exactPos = _playerFlow.value?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        val wasPlaying = _playerFlow.value?.playWhenReady ?: true
        lastKnownPositionMs = exactPos
        explicitVideoTrackSelected = false

        val effectiveHeaders = if (quality.effectiveHeadersMap().isNotEmpty()) quality.headers else current.headers
        val effectiveMap = if (quality.effectiveHeadersMap().isNotEmpty()) {
            quality.effectiveHeadersMap()
        } else {
            current.effectiveHeadersMap()
        }
        val label = quality.resolutionHeight?.let { "${it}p" } ?: quality.label
        _uiState.update {
            it.copy(
                selectedQuality = VideoQualityOption.AUTO,
                selectedQualityLabel = label,
                activeProviderQualityUrl = quality.streamUrl,
            )
        }
        val updated = current.copy(
            streamUrl = quality.streamUrl,
            mimeType = quality.mimeType,
            headers = effectiveHeaders,
            requestHeaders = effectiveMap,
        )
        applyResolvedPlayback(updated, startPositionMs = exactPos, playWhenReady = wasPlaying)
    }

    /**
     * Adjusts subtitle timing offset in 0.5s increments clamped to [-5.0s, +5.0s].
     * Re-applies the active MediaItem seamlessly at exact position so SubtitleOffsetDataSource shifts cues immediately.
     */
    fun adjustSubtitleOffset(deltaMs: Long) {
        val current = _uiState.value.subtitleOffsetMs
        val next = SubtitleTimestampShifter.clampOffsetMs(current + deltaMs)
        if (next == current) return
        _uiState.update { it.copy(subtitleOffsetMs = next) }
        updateZeroRestartSubtitleCues(lastKnownPositionMs)
        if (primaryOverlayCues.isEmpty() && activeSubtitleConfigs.isNotEmpty()) {
            reattachCurrentMediaPreservingPosition(enableSubtitles = _uiState.value.selectedSubtitleLabel != null)
        }
    }

    fun resetSubtitleOffset() {
        if (_uiState.value.subtitleOffsetMs == 0L) return
        _uiState.update { it.copy(subtitleOffsetMs = 0L) }
        updateZeroRestartSubtitleCues(lastKnownPositionMs)
        if (primaryOverlayCues.isEmpty() && activeSubtitleConfigs.isNotEmpty()) {
            reattachCurrentMediaPreservingPosition(enableSubtitles = _uiState.value.selectedSubtitleLabel != null)
        }
    }

    /**
     * Adjusts Bluetooth audio sync latency compensation in 50ms increments clamped to [-500ms, +500ms],
     * persisted in DataStore and synchronized with subtitle cue timing.
     */
    fun adjustAudioSyncOffset(deltaMs: Long) {
        val current = _uiState.value.audioSyncOffsetMs
        val next = AudioSyncOffsetHelper.clampOffsetMs(current + deltaMs)
        if (next == current) return
        _uiState.update { it.copy(audioSyncOffsetMs = next) }
        viewModelScope.launch { settingsStore?.saveAudioSyncOffsetMs(next) }
        updateZeroRestartSubtitleCues(lastKnownPositionMs)
    }

    fun resetAudioSyncOffset() {
        if (_uiState.value.audioSyncOffsetMs == 0L) return
        _uiState.update { it.copy(audioSyncOffsetMs = 0L) }
        viewModelScope.launch { settingsStore?.saveAudioSyncOffsetMs(0L) }
        updateZeroRestartSubtitleCues(lastKnownPositionMs)
    }

    private fun reattachCurrentMediaPreservingPosition(enableSubtitles: Boolean) {
        val playback = resolvedPlayback ?: return
        val player = _playerFlow.value ?: return
        val resumePos = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.playWhenReady
        lastKnownPositionMs = resumePos

        if (enableSubtitles) {
            val paramsBuilder = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            if (preferredSubtitlePref != SubtitleLanguagePreference.OFF) {
                paramsBuilder.setPreferredTextLanguage(preferredSubtitlePref.code)
            }
            player.trackSelectionParameters = paramsBuilder.build()
        }

        val updatedMediaItem = Media3Item.Builder()
            .setUri(Uri.parse(playback.streamUrl))
            .setMimeType(playback.mimeType)
            .setSubtitleConfigurations(activeSubtitleConfigs)
            .build()

        player.setMediaItem(updatedMediaItem, if (playback.isLive) C.TIME_UNSET else resumePos)
        player.prepare()
        player.playWhenReady = wasPlaying
    }

    private fun prepareSingleExoPlayer(
        playback: ResolvedPlayback,
        startPositionMs: Long,
        playWhenReady: Boolean = true,
    ) {
        val sanitizedHeadersMap = AnimeHttpDataSourceBuilder.buildRequestHeaders(playback.effectiveHeadersMap())
        activeRequestHeaders = sanitizedHeadersMap
        lastPreparedStartPositionMs = startPositionMs
        lastPreparedHeaders = sanitizedHeadersMap
        playAttemptStartMs = System.currentTimeMillis()
        reachedFirstFrameForAttempt = false
        midPlaybackRebufferCount = 0
        activeMirrorHostKey = if (playback.isOfflinePlayback) {
            null
        } else {
            MirrorHealthScorer.extractHostKeyFromUrl(playback.streamUrl) ?: playback.providerId
        }

        val existingPlayer = _playerFlow.value
        val player = existingPlayer ?: createExoPlayer(sanitizedHeadersMap)

        if (player == null) {
            persistCurrentProgress(explicitPosMs = startPositionMs)
            return
        }

        if (existingPlayer != null) {
            // Flush previous timeline, duration, and subtitle renderers completely before loading a new stream.
            existingPlayer.stop()
            existingPlayer.clearMediaItems()
        }

        val subPref = preferredSubtitlePref
        val paramsBuilder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        if (subPref == SubtitleLanguagePreference.OFF) {
            paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val hasPreferredSub = playback.externalSubtitles.any {
                subPref.matchesLanguage(it.language) || subPref.matchesLanguage(it.label)
            }
            val hasEnglishForAnime = source.isAnime && playback.externalSubtitles.any {
                it.language.equals("en", ignoreCase = true) || it.label.contains("english", ignoreCase = true)
            }
            paramsBuilder.setTrackTypeDisabled(
                C.TRACK_TYPE_TEXT,
                !hasPreferredSub && !hasEnglishForAnime && playback.externalSubtitles.isEmpty(),
            )
            paramsBuilder.setPreferredTextLanguage(if (hasEnglishForAnime && !hasPreferredSub) "en" else subPref.code)
        }
        if (preferredAudioPref != AudioLanguagePreference.AUTO && !source.isAnime) {
            paramsBuilder.setPreferredAudioLanguage(preferredAudioPref.code)
        }
        player.trackSelectionParameters = paramsBuilder.build()
        if (_uiState.value.selectedQuality != VideoQualityOption.AUTO) {
            applyQualityParameters(player, _uiState.value.selectedQuality)
        }

        val mediaItem = Media3Item.Builder()
            .setUri(Uri.parse(playback.streamUrl))
            .setMimeType(playback.mimeType)
            .setSubtitleConfigurations(activeSubtitleConfigs)
            .build()

        val standaloneAudio = resolveSafeStandaloneAudioUri(playback.standaloneAudioUrl)
        val factoryForMerge = activeMediaSourceFactory
        if (standaloneAudio != null && factoryForMerge != null) {
            val videoSource = factoryForMerge.createMediaSource(mediaItem)
            val audioMediaItem = Media3Item.Builder()
                .setUri(standaloneAudio)
                .build()
            val audioSource = factoryForMerge.createMediaSource(audioMediaItem)
            val mergedSource = MergingMediaSource(videoSource, audioSource)
            player.setMediaSource(mergedSource, if (playback.isLive) C.TIME_UNSET else startPositionMs)
        } else {
            player.setMediaItem(mediaItem, if (playback.isLive) C.TIME_UNSET else startPositionMs)
        }
        player.setPlaybackSpeed(_uiState.value.playbackSpeed)
        player.prepare()
        player.playWhenReady = playWhenReady
        playerReleasedByStop = false

        persistCurrentProgress(explicitPosMs = startPositionMs, playerOverride = player)
        if (existingPlayer == null) {
            _playerFlow.value = player
        }
        startTickers()
    }

    private fun resolveSafeStandaloneAudioUri(rawUrl: String?): Uri? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        UrlSecurity.sanitizeHttpsUrlOrNull(trimmed)?.let { return Uri.parse(it) }
        val parsed = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        if (parsed.scheme.equals("file", ignoreCase = true) || trimmed.startsWith("/")) {
            val path = if (trimmed.startsWith("/")) trimmed else parsed.path ?: return null
            val candidate = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
            val trustedAudioRoot = runCatching {
                AnimeHttpDataSourceBuilder.trustedAudioDir(appContext).canonicalFile
            }.getOrNull() ?: return null
            val isInsideTrusted = candidate.path.startsWith(trustedAudioRoot.path + File.separator)
            if (isInsideTrusted && candidate.exists() && candidate.length() > 0L) {
                return Uri.fromFile(candidate)
            }
        }
        return null
    }

    private fun createExoPlayer(initialHeaders: Map<String, String>): ExoPlayer? {
        if (exoPlayerCreator != null) {
            return exoPlayerCreator.invoke(initialHeaders)
        }
        val dataSourceFactory = AnimeHttpDataSourceBuilder.createUnifiedMediaDataSourceFactory(
            appContext = appContext,
            headersProvider = { activeRequestHeaders },
            offlineCache = offlineCache,
            subtitleOffsetMsProvider = { _uiState.value.subtitleOffsetMs + _uiState.value.audioSyncOffsetMs },
            okHttpClient = mediaHttpClient,
            hostHeaderRulesProvider = hostHeaderRulesProvider,
            offlineOnlyProvider = {
                resolvedPlayback?.isOfflinePlayback == true || !isNetworkAvailableProvider()
            },
        )
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        activeMediaSourceFactory = mediaSourceFactory

        return ExoPlayerHardeningConfig.buildHardenedExoPlayer(
            context = appContext,
            mediaSourceFactory = mediaSourceFactory,
        ).apply {
            addListener(playerListener)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            OmniAudioSessionBridge.activePlayer = this
            val sessionId = audioSessionId
            if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                audioDspController.attachToSession(sessionId, _uiState.value.audioDsp)
            }
        }
    }

    fun cycleAspectRatio() {
        _uiState.update { it.copy(aspectRatioMode = it.aspectRatioMode.next()) }
    }

    fun selectAspectRatio(mode: OttAspectRatioMode) {
        _uiState.update { it.copy(aspectRatioMode = mode) }
    }

    // --- Watch Screen Metadata, My List & Quick Download ---

    private fun observeWatchlistAndLoadWatchMetadata() {
        if (!source.isAnime && libraryRepository != null) {
            viewModelScope.launch {
                libraryRepository.observeIsInWatchlist(source, exactId).collect { saved ->
                    _uiState.update { it.copy(isInMyList = saved) }
                }
            }
        } else if (source.isAnime && animeRepository != null && anilistId > 0) {
            viewModelScope.launch {
                animeRepository.observeCollectionEntry(anilistId).collect { entry ->
                    _uiState.update { it.copy(isInMyList = entry != null) }
                }
            }
        }

        viewModelScope.launch {
            if (source.isAnime) {
                val repo = animeRepository ?: return@launch
                val res = repo.getAnimeDetails(anilistId, forceRefresh = false)
                if (res is AnimeServiceResult.Success) {
                    val item = res.data
                    animeItemForCollection = item
                    _uiState.update {
                        it.copy(
                            baseTitle = item.title.ifBlank { it.baseTitle },
                            posterUrl = item.coverImageUrl ?: item.bannerImageUrl ?: it.posterUrl,
                            overview = item.synopsis,
                            year = item.seasonYear?.toString(),
                            rating = item.averageScore?.div(10.0),
                            genres = item.genres,
                        )
                    }
                }
            } else {
                val repo = catalogRepository ?: return@launch
                val cached = repo.getCachedItem(source, exactId)
                if (cached != null) {
                    _uiState.update {
                        it.copy(
                            baseTitle = cached.title.ifBlank { it.baseTitle },
                            posterUrl = cached.posterUrl ?: cached.backdropUrl ?: it.posterUrl,
                            overview = cached.overview.ifBlank { it.overview },
                            year = cached.year ?: it.year,
                            rating = cached.rating ?: it.rating,
                        )
                    }
                }
                val detailsRes = repo.getDetails(source, exactId)
                if (detailsRes is RepoResult.Success) {
                    val details = detailsRes.data
                    if (!details.imdbId.isNullOrBlank()) {
                        resolvedImdbId = details.imdbId
                    }
                    mediaItemForLibrary = details.item
                    val availableSeasons = details.seasons
                        .map { it.seasonNumber }
                        .filter { it > 0 }
                        .distinct()
                        .sorted()
                    _uiState.update { state ->
                        state.copy(
                            baseTitle = details.item.title.ifBlank { state.baseTitle },
                            posterUrl = details.item.posterUrl ?: details.item.backdropUrl ?: state.posterUrl,
                            overview = details.item.overview.ifBlank { state.overview },
                            year = details.item.year ?: state.year,
                            rating = details.item.rating ?: state.rating,
                            genres = details.genres.ifEmpty { state.genres },
                            upNextItems = details.similar.take(12),
                            availableSeasons = if (state.availableSeasons.isEmpty()) availableSeasons else state.availableSeasons,
                            seasonEpisodes = if (state.seasonEpisodes.isEmpty() && details.initialSeasonEpisodes.isNotEmpty()) {
                                details.initialSeasonEpisodes
                            } else {
                                state.seasonEpisodes
                            },
                        )
                    }
                }
            }
        }
    }

    fun toggleMyList() {
        viewModelScope.launch {
            if (source.isAnime) {
                val repo = animeRepository ?: return@launch
                if (_uiState.value.isInMyList) {
                    repo.removeFromCollection(anilistId)
                    _uiState.update { it.copy(snackbarMessage = "Removed from My List") }
                } else {
                    repo.saveToCollection(
                        item = animeItemForCollection,
                        status = com.example.anime.domain.model.AnimeCollectionStatus.PLAN_TO_WATCH,
                    )
                    _uiState.update { it.copy(snackbarMessage = "Added to My List") }
                }
            } else {
                val repo = libraryRepository ?: return@launch
                val item = mediaItemForLibrary ?: MediaItem(
                    exactId = exactId,
                    source = source,
                    title = _uiState.value.baseTitle.ifBlank { initialTitle },
                    overview = _uiState.value.overview,
                    posterUrl = _uiState.value.posterUrl,
                    year = _uiState.value.year,
                    rating = _uiState.value.rating,
                )
                val added = repo.toggleWatchlist(item)
                _uiState.update {
                    it.copy(snackbarMessage = if (added) "Added to My List" else "Removed from My List")
                }
            }
        }
    }

    fun openDownloadPicker() {
        val repo = offlineDownloadRepository ?: return
        val playback = resolvedPlayback ?: run {
            _uiState.update { it.copy(snackbarMessage = "Wait for stream to load before downloading") }
            return
        }
        if (playback.isLive) {
            _uiState.update { it.copy(snackbarMessage = "Live streams cannot be saved offline.") }
            return
        }
        if (playback.isOfflinePlayback) {
            _uiState.update { it.copy(snackbarMessage = "Already saved offline.") }
            return
        }
        if (!repo.isDownloadableStream(playback.streamUrl, playback.title)) {
            _uiState.update {
                it.copy(
                    downloadSheetState = DownloadSheetUiState.Error(
                        title = _uiState.value.title.ifBlank { playback.title },
                        message = OfflineDownloadRepository.BLOCKED_STREAM_MESSAGE,
                    ),
                )
            }
            return
        }
        val targetTitle = _uiState.value.title.ifBlank { playback.title }
        val seriesTitle = if (source.isSeries || source.isAnime) {
            _uiState.value.baseTitle.ifBlank { initialTitle }.takeIf { it.isNotBlank() }
        } else {
            null
        }
        _uiState.update {
            it.copy(
                downloadSheetState = DownloadSheetUiState.Resolving(title = targetTitle),
            )
        }
        viewModelScope.launch {
            val mergedSubtitles = buildList {
                activeSelectedOnlineSubtitle?.let { add(it) }
                addAll(playback.externalSubtitles)
            }.distinctBy { it.url }
            val playbackWithSubs = playback.copy(externalSubtitles = mergedSubtitles)
            val options = repo.inspectAndBuildOptionsFromPlayback(
                playback = playbackWithSubs,
                title = targetTitle,
                posterUrl = _uiState.value.posterUrl,
                seriesTitle = seriesTitle,
                season = currentSeasonNumber,
                episode = currentEpisodeNumber,
            )
            _uiState.update {
                it.copy(
                    downloadSheetState = DownloadSheetUiState.Ready(options = options),
                )
            }
        }
    }

    fun dismissDownloadSheet() {
        _uiState.update { it.copy(downloadSheetState = DownloadSheetUiState.Hidden) }
    }

    fun confirmDownload(spec: DownloadRequestSpec) {
        val repo = offlineDownloadRepository ?: return
        viewModelScope.launch {
            val finalSpec = spec.copy(
                episodeId = spec.episodeId ?: currentAnimeEpisodeId.takeIf { it.isNotBlank() },
            )
            when (val result = repo.enqueueDownloadChecked(finalSpec)) {
                is DownloadEnqueueResult.Enqueued -> {
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = true,
                            downloadSheetState = DownloadSheetUiState.Hidden,
                            snackbarMessage = "Downloading ${finalSpec.title}",
                        )
                    }
                }
                is DownloadEnqueueResult.BlockedStream -> {
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = false,
                            downloadSheetState = DownloadSheetUiState.Error(
                                title = finalSpec.title,
                                message = result.message,
                            ),
                        )
                    }
                }
                is DownloadEnqueueResult.InsufficientStorage -> {
                    val freeMb = StorageSpaceChecker.formatFreeMb(result.availableBytes)
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = false,
                            downloadSheetState = DownloadSheetUiState.Error(
                                title = finalSpec.title,
                                message = "Not enough storage ($freeMb MB free). Free at least 500 MB to download.",
                            ),
                        )
                    }
                }
                is DownloadEnqueueResult.Failed -> {
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = false,
                            downloadSheetState = DownloadSheetUiState.Error(
                                title = finalSpec.title,
                                message = "Unable to start download.",
                            ),
                        )
                    }
                }
            }
        }
    }

    fun enqueueCurrentDownload() {
        val repo = offlineDownloadRepository ?: return
        val playback = resolvedPlayback ?: run {
            _uiState.update { it.copy(snackbarMessage = "Wait for stream to load before downloading") }
            return
        }
        viewModelScope.launch {
            val mediaType = when {
                source.isAnime -> DownloadMediaType.ANIME
                source.isSeries -> DownloadMediaType.SERIES
                else -> DownloadMediaType.MOVIE
            }
            val mergedSubtitles = buildList {
                activeSelectedOnlineSubtitle?.let { add(it) }
                addAll(playback.externalSubtitles)
            }.distinctBy { it.url }
            val seriesTitle = if (source.isSeries || source.isAnime) {
                _uiState.value.baseTitle.ifBlank { initialTitle }.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val spec = DownloadRequestSpec(
                mediaId = exactId,
                mediaType = mediaType,
                mediaSource = source,
                title = _uiState.value.title.ifBlank { playback.title },
                seriesTitle = seriesTitle,
                season = currentSeasonNumber,
                episode = currentEpisodeNumber,
                episodeId = currentAnimeEpisodeId.takeIf { it.isNotBlank() },
                posterUrl = _uiState.value.posterUrl,
                streamUrl = playback.streamUrl,
                mimeType = playback.mimeType,
                qualityLabel = _uiState.value.selectedQualityLabel,
                audioLanguage = if (source.isAnime) _uiState.value.animeAudioTrack.name else "Hindi",
                headers = playback.headers,
                customHeaders = playback.effectiveHeadersMap(),
                subtitles = mergedSubtitles,
                standaloneAudioUrl = playback.standaloneAudioUrl,
            )
            when (val result = repo.enqueueDownloadChecked(spec)) {
                is DownloadEnqueueResult.Enqueued -> {
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = true,
                            snackbarMessage = "Download started",
                        )
                    }
                }
                is DownloadEnqueueResult.BlockedStream -> {
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = false,
                            snackbarMessage = result.message,
                        )
                    }
                }
                is DownloadEnqueueResult.InsufficientStorage -> {
                    val freeMb = StorageSpaceChecker.formatFreeMb(result.availableBytes)
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = false,
                            snackbarMessage = "Not enough storage ($freeMb MB free). Free at least 500 MB to download.",
                        )
                    }
                }
                is DownloadEnqueueResult.Failed -> {
                    _uiState.update {
                        it.copy(
                            isDownloadEnqueued = false,
                            snackbarMessage = "Unable to start download",
                        )
                    }
                }
            }
        }
    }

    fun clearSnackbarMessage() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showTransientMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    // --- Hardware 5-Band Audio DSP, BassBoost & LoudnessEnhancer (101-200%) ---

    private fun ensureDspAttached() {
        val sessionId = _playerFlow.value?.audioSessionId ?: return
        if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
            audioDspController.attachToSession(sessionId, _uiState.value.audioDsp)
        }
    }

    fun setAudioDspEnabled(enabled: Boolean) {
        val updated = _uiState.value.audioDsp.copy(enabled = enabled)
        _uiState.update { it.copy(audioDsp = updated) }
        ensureDspAttached()
        audioDspController.applyState(updated)
    }

    fun selectAudioDspPreset(preset: AudioDspPreset) {
        val updated = _uiState.value.audioDsp.copy(
            enabled = preset != AudioDspPreset.FLAT || _uiState.value.audioDsp.enabled,
            preset = preset,
            bandLevelsMb = preset.bandLevelsMb,
            bassBoostStrength = preset.defaultBassStrength,
        )
        _uiState.update { it.copy(audioDsp = updated) }
        ensureDspAttached()
        audioDspController.applyState(updated)
    }

    fun setAudioDspBandLevel(bandIndex: Int, levelMb: Int) {
        val current = _uiState.value.audioDsp
        if (bandIndex !in 0..4) return
        val nextBands = current.bandLevelsMb.toMutableList()
        while (nextBands.size < 5) nextBands.add(0)
        nextBands[bandIndex] = levelMb.coerceIn(AudioDspController.MIN_BAND_MB, AudioDspController.MAX_BAND_MB)
        val updated = current.copy(enabled = true, bandLevelsMb = nextBands)
        _uiState.update { it.copy(audioDsp = updated) }
        ensureDspAttached()
        audioDspController.applyState(updated)
    }

    fun setBassBoostStrength(strength: Int) {
        val clamped = strength.coerceIn(0, AudioDspController.MAX_BASS_STRENGTH)
        val updated = _uiState.value.audioDsp.copy(
            enabled = if (clamped > 0) true else _uiState.value.audioDsp.enabled,
            bassBoostStrength = clamped,
        )
        _uiState.update { it.copy(audioDsp = updated) }
        ensureDspAttached()
        audioDspController.applyState(updated)
    }

    fun setVolumeBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(100, 200)
        if (_uiState.value.audioDsp.volumeBoostPercent == clamped) return
        val updated = _uiState.value.audioDsp.copy(volumeBoostPercent = clamped)
        _uiState.update { it.copy(audioDsp = updated) }
        ensureDspAttached()
        audioDspController.applyState(updated)
    }

    // --- Video Calibration, A-B Repeat Loop, Sleep Timer & Audio-Only Background ---

    fun updateVideoCalibration(
        contrast: Float = _uiState.value.videoCalibration.contrast,
        saturation: Float = _uiState.value.videoCalibration.saturation,
        nightWarmth: Float = _uiState.value.videoCalibration.nightWarmth,
    ) {
        _uiState.update {
            it.copy(
                videoCalibration = VideoCalibrationState(
                    contrast = contrast.coerceIn(0.5f, 1.5f),
                    saturation = saturation.coerceIn(0.0f, 2.0f),
                    nightWarmth = nightWarmth.coerceIn(0.0f, 1.0f),
                ),
            )
        }
    }

    fun resetVideoCalibration() {
        _uiState.update { it.copy(videoCalibration = VideoCalibrationState()) }
    }

    fun toggleAbRepeatStep() {
        val pos = _playerFlow.value?.currentPosition ?: lastKnownPositionMs
        val next = _uiState.value.abRepeat.toggleStep(pos)
        _uiState.update { it.copy(abRepeat = next) }
    }

    fun clearAbRepeat() {
        _uiState.update { it.copy(abRepeat = AbRepeatLoopState()) }
    }

    fun selectSleepTimer(option: SleepTimerOption) {
        val duration = option.durationMs
        sleepTimerDeadlineMs = if (duration != null && duration > 0L) {
            System.currentTimeMillis() + duration
        } else {
            null
        }
        _uiState.update {
            it.copy(
                sleepTimerOption = option,
                sleepTimerRemainingMs = duration?.takeIf { d -> d > 0L },
                snackbarMessage = if (option == SleepTimerOption.OFF) "Sleep timer off" else "Sleep timer: ${option.label}",
            )
        }
    }

    fun toggleAudioOnlyBackground() {
        val next = !_uiState.value.isAudioOnlyBackground
        val player = _playerFlow.value
        if (player != null) {
            OmniAudioSessionBridge.activePlayer = player
            // Disable video renderer track in Audio-Only mode to save battery/GPU
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, next)
                .build()
        }
        if (next) {
            OmniAudioSessionBridge.startAudioBackgroundService(appContext)
        } else {
            OmniAudioSessionBridge.stopAudioBackgroundService(appContext)
        }
        _uiState.update {
            it.copy(
                isAudioOnlyBackground = next,
                snackbarMessage = if (next) "Audio-Only background playback active" else "Video playback restored",
            )
        }
    }

    // --- Live Online Subtitles Search, Zero-Restart Cue Binding & Bilingual Dual-Subtitles ---

    fun searchOnlineSubtitles(query: String, languageCode: String? = null) {
        val repo = effectiveOnlineSubtitleRepo ?: return
        onlineSubtitleSearchJob?.cancel()
        onlineSubtitleSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearchingOnlineSubtitles = true) }
            val effectiveQuery = query.trim().ifBlank { _uiState.value.baseTitle.ifBlank { initialTitle } }
            val archiveId = exactId.takeIf { source == MediaSource.ARCHIVE_MOVIE }
            val results = repo.searchSubtitles(
                query = effectiveQuery,
                imdbId = resolvedImdbId,
                isSeries = source.isSeries,
                seasonNumber = currentSeasonNumber,
                episodeNumber = currentEpisodeNumber,
                languageCode = languageCode,
                archiveItemId = archiveId,
            )
            _uiState.update {
                it.copy(
                    onlineSubtitleResults = results,
                    isSearchingOnlineSubtitles = false,
                )
            }
        }
    }

    /**
     * Downloads and binds an online `.srt`/`.vtt` track directly to the Compose subtitle overlay
     * with ZERO ExoPlayer restart or seek interruption. Supports both Primary and Secondary
     * bilingual dual-subtitle slots simultaneously.
     */
    fun bindOnlineSubtitleZeroRestart(
        track: ExternalSubtitleTrack,
        isSecondary: Boolean = false,
    ) {
        val repo = effectiveOnlineSubtitleRepo ?: return
        viewModelScope.launch {
            val cues = repo.fetchAndParseCues(track, activeRequestHeaders)
            if (cues.isEmpty()) {
                _uiState.update { it.copy(snackbarMessage = "Could not load subtitle cues") }
                return@launch
            }
            if (isSecondary) {
                secondaryOverlayCues = cues
                _uiState.update {
                    it.copy(
                        secondarySubtitleLabel = track.label,
                        snackbarMessage = "Secondary subtitle: ${track.label}",
                    )
                }
            } else {
                primaryOverlayCues = cues
                activeSelectedOnlineSubtitle = track
                // Disable ExoPlayer built-in text renderer to prevent duplicate primary captions
                _playerFlow.value?.let { p ->
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                }
                val matchedPref = SubtitleLanguagePreference.entries.firstOrNull { pref ->
                    pref != SubtitleLanguagePreference.OFF &&
                        (pref.matchesLanguage(track.language) || pref.matchesLanguage(track.label))
                }
                if (matchedPref != null) {
                    preferredSubtitlePref = matchedPref
                    settingsStore?.savePreferredSubtitleLanguage(matchedPref)
                }
                _uiState.update {
                    it.copy(
                        selectedSubtitleLabel = track.label,
                        snackbarMessage = "Subtitle loaded: ${track.label}",
                    )
                }
            }
            updateZeroRestartSubtitleCues(lastKnownPositionMs)
        }
    }

    fun clearSecondarySubtitle() {
        secondaryOverlayCues = emptyList()
        _uiState.update {
            it.copy(
                secondarySubtitleLabel = null,
                secondaryOverlayCueText = null,
            )
        }
    }

    private fun updateZeroRestartSubtitleCues(positionMs: Long) {
        val offset = _uiState.value.subtitleOffsetMs + _uiState.value.audioSyncOffsetMs
        val primaryText = SrtVttCueParser.activeCueTextAt(primaryOverlayCues, positionMs, offset)
        val secondaryText = SrtVttCueParser.activeCueTextAt(secondaryOverlayCues, positionMs, offset)
        if (primaryText != _uiState.value.primaryOverlayCueText ||
            secondaryText != _uiState.value.secondaryOverlayCueText
        ) {
            _uiState.update {
                it.copy(
                    primaryOverlayCueText = primaryText,
                    secondaryOverlayCueText = secondaryText,
                )
            }
        }
    }

    // --- Cast LAN Bridge & External Player ---

    fun getActivePlayableUrl(): String? = resolvedPlayback?.streamUrl

    fun startLanCastBridge() {
        val streamUrl = resolvedPlayback?.streamUrl
        if (streamUrl.isNullOrBlank()) {
            _uiState.update { it.copy(snackbarMessage = "No active stream to cast") }
            return
        }
        val bridgeUrl = lanCastBridge.start(streamUrl, _uiState.value.title)
        _uiState.update {
            it.copy(
                lanCastUrl = bridgeUrl,
                snackbarMessage = if (bridgeUrl != null) "LAN Cast bridge active" else "Unable to start Cast bridge",
            )
        }
    }

    fun stopLanCastBridge() {
        lanCastBridge.stop()
        _uiState.update { it.copy(lanCastUrl = null, snackbarMessage = "LAN Cast bridge stopped") }
    }

    // --- Watch Party (Host / Join 6-char room code, millisecond sync, chat & emoji bursts) ---

    fun hostWatchParty() {
        val player = _playerFlow.value
        val state = watchPartyEngine.hostRoom(
            initialPositionMs = player?.currentPosition ?: lastKnownPositionMs,
            isPlaying = player?.isPlaying == true,
            playbackSpeed = _uiState.value.playbackSpeed,
        )
        _uiState.update { it.copy(watchParty = state, snackbarMessage = "Watch Party ${state.roomCode} started") }
        startWatchPartyLoop()
    }

    fun joinWatchParty(roomCode: String, hostEndpoint: String? = null): Boolean {
        val state = watchPartyEngine.joinRoom(roomCode, hostEndpoint) ?: run {
            _uiState.update { it.copy(snackbarMessage = "Enter a valid 6-character room code") }
            return false
        }
        _uiState.update { it.copy(watchParty = state, snackbarMessage = "Joined Watch Party ${state.roomCode}") }
        startWatchPartyLoop()
        return true
    }

    fun sendWatchPartyChat(text: String) {
        viewModelScope.launch {
            val sender = if (_uiState.value.watchParty.isHost) "Host" else "You"
            val updated = watchPartyEngine.sendChatMessage(sender, text)
            _uiState.update { it.copy(watchParty = updated) }
        }
    }

    fun sendWatchPartyEmoji(emoji: String) {
        viewModelScope.launch {
            val sender = if (_uiState.value.watchParty.isHost) "Host" else "You"
            val updated = watchPartyEngine.sendEmojiBurst(sender, emoji)
            _uiState.update { it.copy(watchParty = updated) }
        }
    }

    fun leaveWatchParty() {
        watchPartySyncJob?.cancel()
        val cleared = watchPartyEngine.leaveRoom()
        _uiState.update { it.copy(watchParty = cleared, snackbarMessage = "Left Watch Party") }
    }

    private fun startWatchPartyLoop() {
        watchPartySyncJob?.cancel()
        watchPartySyncJob = viewModelScope.launch {
            while (isActive && _uiState.value.watchParty.isActive) {
                val player = _playerFlow.value
                val currentParty = _uiState.value.watchParty
                if (currentParty.isHost) {
                    watchPartyEngine.updateHostPlayback(
                        isPlaying = player?.isPlaying == true,
                        positionMs = player?.currentPosition ?: lastKnownPositionMs,
                        playbackSpeed = _uiState.value.playbackSpeed,
                    )
                    val refreshed = watchPartyEngine.pruneExpiredEmojiBursts()
                    _uiState.update { it.copy(watchParty = refreshed) }
                } else {
                    val (refreshed, adjustment) = watchPartyEngine.pollGuestSync(
                        localPositionMs = player?.currentPosition ?: lastKnownPositionMs,
                        localIsPlaying = player?.isPlaying == true,
                    )
                    val pruned = watchPartyEngine.pruneExpiredEmojiBursts()
                    _uiState.update { it.copy(watchParty = pruned.copy(lastSyncDriftMs = refreshed.lastSyncDriftMs)) }
                    if (adjustment != null && player != null) {
                        if (adjustment.targetPositionMs != null) {
                            player.seekTo(adjustment.targetPositionMs)
                        }
                        if (adjustment.shouldPlay && !player.isPlaying) {
                            player.play()
                        } else if (!adjustment.shouldPlay && player.isPlaying) {
                            player.pause()
                        }
                    }
                }
                delay(1_000L)
            }
        }
    }

    private fun applyQualityParameters(player: ExoPlayer, option: VideoQualityOption) {
        player.trackSelectionParameters = buildQualityTrackSelectionParameters(
            current = player.trackSelectionParameters,
            option = option,
            mobileDataSaverCapHeight = if (explicitVideoTrackSelected) null else activeMobileDataSaverCapHeight,
        )
    }

    /**
     * Skips a specific detected Intro, Recap, or Outro segment cleanly and displays an Undo toast.
     */
    fun skipSegment(segment: SkipSegment) {
        if (_uiState.value.isLive) return
        val currentPos = _playerFlow.value?.currentPosition ?: _uiState.value.currentPositionMs
        autoSkippedSegmentIds.add(segment.id)
        seekTo(segment.endMs)
        showAutoSkipUndoToast(segment, previousPositionMs = currentPos)
    }

    /**
     * Skips the active Intro/Recap segment if one is known from AniSkip/IntroDB; otherwise falls
     * back cleanly to the +85s jump. Returns `true` when an exact segment was skipped, `false` when
     * the +85s fallback was used.
     */
    fun skipIntro(): Boolean {
        if (_uiState.value.isLive) return false
        val currentPos = _playerFlow.value?.currentPosition ?: _uiState.value.currentPositionMs
        val activeSegment = _uiState.value.skipSegments.firstOrNull { seg ->
            (seg.type == SkipSegmentType.INTRO || seg.type == SkipSegmentType.RECAP) &&
                currentPos in seg.startMs until seg.endMs
        } ?: _uiState.value.skipSegments.firstOrNull { seg ->
            seg.type == SkipSegmentType.INTRO && currentPos < seg.endMs
        }
        return if (activeSegment != null) {
            skipSegment(activeSegment)
            true
        } else {
            seekBy(SKIP_INTRO_DELTA_MS)
            false
        }
    }

    fun undoLastAutoSkip() {
        val toast = _uiState.value.autoSkipUndoToast ?: return
        undoToastJob?.cancel()
        autoSkippedSegmentIds.add(toast.segmentId)
        _uiState.update { it.copy(autoSkipUndoToast = null) }
        seekTo(toast.previousPositionMs)
    }

    private fun loadSkipSegmentsForActiveEpisode(knownDurationSec: Long = 0L) {
        skipSegmentsJob?.cancel()
        if (_uiState.value.isLive) return
        val effectiveDurationSec = knownDurationSec.coerceAtLeast(0L)
        if (effectiveDurationSec > 0L) {
            skipSegmentsLoadedWithDuration = true
        }
        skipSegmentsJob = viewModelScope.launch {
            val segments = when {
                source.isAnime -> {
                    val epNum = currentEpisodeNumber ?: return@launch
                    val malId = effectiveSkipSegmentsRepo.resolveMalIdForAnime(
                        anilistId = anilistId,
                        knownMalId = animeItemForCollection.malId,
                    ) ?: animeRepository?.getAnimeDetails(anilistId)?.let { res ->
                        (res as? AnimeServiceResult.Success)?.data?.malId
                    }
                    if (malId != null && malId > 0) {
                        effectiveSkipSegmentsRepo.getAnimeSkipSegments(
                            malId = malId,
                            episodeNumber = epNum,
                            episodeLengthSec = effectiveDurationSec,
                        )
                    } else {
                        emptyList()
                    }
                }
                source.isSeries -> {
                    val epNum = currentEpisodeNumber ?: return@launch
                    val season = currentSeasonNumber ?: 1
                    val imdbId = resolvedImdbId
                        ?: exactId.takeIf { it.startsWith("tt", ignoreCase = true) }
                        ?: resolveImdbIdForSubtitles()?.also { resolvedImdbId = it }
                    if (!imdbId.isNullOrBlank()) {
                        effectiveSkipSegmentsRepo.getSeriesSkipSegments(
                            imdbId = imdbId,
                            seasonNumber = season,
                            episodeNumber = epNum,
                        )
                    } else {
                        emptyList()
                    }
                }
                source == MediaSource.CINEMETA_MOVIE || source == MediaSource.TMDB_MOVIE -> {
                    val imdbId = resolvedImdbId
                        ?: exactId.takeIf { it.startsWith("tt", ignoreCase = true) }
                        ?: resolveImdbIdForSubtitles()?.also { resolvedImdbId = it }
                    if (!imdbId.isNullOrBlank()) {
                        effectiveSkipSegmentsRepo.getMovieSkipSegments(imdbId = imdbId)
                    } else {
                        emptyList()
                    }
                }
                else -> emptyList()
            }
            if (segments.isNotEmpty()) {
                _uiState.update { it.copy(skipSegments = segments) }
            }
        }
    }

    internal fun setAutoSkipIntrosAndRecapsForTest(enabled: Boolean) {
        autoSkipIntrosAndRecapsEnabled = enabled
        _uiState.update { it.copy(autoSkipIntrosAndRecaps = enabled) }
    }

    internal fun setSkipSegmentsForTest(segments: List<SkipSegment>) {
        autoSkippedSegmentIds.clear()
        _uiState.update { it.copy(skipSegments = segments) }
    }

    /**
     * Evaluates Auto-Skip Intros & Recaps when enabled in Settings -> Playback & Subtitles.
     * Never auto-skips Outro segments (those display the floating Skip Credits / Next Episode pill).
     */
    internal fun evaluateAutoSkipAtPosition(positionMs: Long): Boolean {
        if (!autoSkipIntrosAndRecapsEnabled) return false
        val segments = _uiState.value.skipSegments
        if (segments.isEmpty() || _uiState.value.isLive) return false
        val match = segments.firstOrNull { seg ->
            (seg.type == SkipSegmentType.INTRO || seg.type == SkipSegmentType.RECAP) &&
                seg.id !in autoSkippedSegmentIds &&
                positionMs in seg.startMs until (seg.endMs - 1_500L)
        } ?: return false

        autoSkippedSegmentIds.add(match.id)
        seekTo(match.endMs)
        showAutoSkipUndoToast(match, previousPositionMs = positionMs)
        return true
    }

    private fun showAutoSkipUndoToast(segment: SkipSegment, previousPositionMs: Long) {
        undoToastJob?.cancel()
        _uiState.update {
            it.copy(
                autoSkipUndoToast = SkipUndoToastState(
                    segmentId = segment.id,
                    segmentLabel = segment.type.label,
                    previousPositionMs = previousPositionMs,
                    skippedToMs = segment.endMs,
                ),
            )
        }
        undoToastJob = viewModelScope.launch {
            delay(AUTO_SKIP_UNDO_TOAST_MS)
            _uiState.update { state ->
                if (state.autoSkipUndoToast?.segmentId == segment.id) {
                    state.copy(autoSkipUndoToast = null)
                } else {
                    state
                }
            }
        }
    }

    /**
     * Background Next-Episode Pre-Resolution:
     * Once an Anime or TV Series episode passes 80% completion OR has <= 3 minutes remaining,
     * pre-resolves episode N + 1 on Dispatchers.IO (checking Offline Downloads first, then
     * StreamOrchestrator / anime stream coordinator) and caches the winning verified stream +
     * backup mirror queue in memory for 10 minutes.
     */
    internal fun maybePreResolveNextEpisode(positionMs: Long, durationMs: Long) {
        val state = _uiState.value
        if (!NextEpisodePreloadCache.shouldTriggerPreResolution(
                positionMs = positionMs,
                durationMs = durationMs,
                hasNextEpisode = state.hasNextEpisode,
                isLive = state.isLive,
                isEpisodic = source.isSeries || source.isAnime,
            )
        ) {
            return
        }

        if (source.isAnime) {
            val next = findNextAnimeEpisode() ?: return
            val track = state.animeAudioTrack
            val key = NextEpisodePreloadCache.buildEpisodeKey(
                source = MediaSource.ANIME,
                exactId = anilistId.toString(),
                seasonNumber = null,
                episodeNumber = next.number,
                animeAudioTrack = track,
            )
            if (nextEpisodePreloadCache.peekIfValid(key) != null) {
                if (!state.nextEpisodePreResolved) {
                    _uiState.update { it.copy(nextEpisodePreResolved = true) }
                }
                return
            }
            if (inFlightPreResolveKey == key && nextEpisodePreResolveJob?.isActive == true) return
            inFlightPreResolveKey = key
            nextEpisodePreResolveJob?.cancel()
            nextEpisodePreResolveJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    // 1. Check Offline Downloads first for instantaneous resolution
                    val offline = offlineDownloadRepository?.getCompletedAnimeDownload(
                        anilistId = anilistId,
                        episodeId = next.episodeId,
                        episodeNumber = next.number,
                    )
                    if (offline != null) {
                        val offlinePlayback = ResolvedPlayback(
                            exactId = anilistId.toString(),
                            source = MediaSource.ANIME,
                            title = offline.title.ifBlank { animeItemForCollection.title },
                            streamUrl = offline.streamUrl,
                            mimeType = offline.mimeType,
                            durationSeconds = null,
                            isLive = false,
                            externalSubtitles = offline.toExternalSubtitles(),
                            headers = offline.headers,
                            requestHeaders = offline.effectiveHeadersMap(),
                            providerId = "offline_cache",
                            episodeNumber = next.number,
                            fromCache = true,
                            standaloneAudioUrl = offline.effectiveLocalAudioUri(),
                            standaloneAudioLanguage = offline.audioLanguage,
                            isOfflinePlayback = true,
                        )
                        nextEpisodePreloadCache.put(key, offlinePlayback, isOffline = true)
                        _uiState.update { it.copy(nextEpisodePreResolved = true) }
                        return@launch
                    }

                    // 2. Otherwise pre-resolve via on-device Anime stream coordinator
                    val repo = animeRepository ?: return@launch
                    val res = repo.getEpisodeStream(
                        anilistId = anilistId,
                        episodeNumber = next.number,
                        episodeId = next.episodeId,
                        audioTrack = track,
                        forceRefresh = false,
                        preferredProviderId = preferredProviderId,
                        excludeProviderIds = excludedProvidersForSession.toSet(),
                    )
                    if (res is AnimeServiceResult.Success) {
                        val mapped = mapAnimeStreamToResolvedPlayback(res.data)
                        nextEpisodePreloadCache.put(key, mapped, isOffline = false)
                        _uiState.update { it.copy(nextEpisodePreResolved = true) }
                    }
                } catch (e: Exception) {
                    AppLogger.w("PlayerViewModel", "Background next-anime pre-resolve skipped", e)
                } finally {
                    if (inFlightPreResolveKey == key) inFlightPreResolveKey = null
                }
            }
        } else if (source.isSeries) {
            val next = findNextEpisodeTarget() ?: return
            val key = NextEpisodePreloadCache.buildEpisodeKey(
                source = source,
                exactId = exactId,
                seasonNumber = next.seasonNumber,
                episodeNumber = next.episodeNumber,
            )
            if (nextEpisodePreloadCache.peekIfValid(key) != null) {
                if (!state.nextEpisodePreResolved) {
                    _uiState.update { it.copy(nextEpisodePreResolved = true) }
                }
                return
            }
            if (inFlightPreResolveKey == key && nextEpisodePreResolveJob?.isActive == true) return
            inFlightPreResolveKey = key
            nextEpisodePreResolveJob?.cancel()
            nextEpisodePreResolveJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    // 1. Check Offline Downloads first for instantaneous resolution
                    val offline = offlineDownloadRepository?.getCompletedDownload(
                        mediaId = exactId,
                        season = next.seasonNumber,
                        episode = next.episodeNumber,
                    )
                    if (offline != null) {
                        val offlinePlayback = ResolvedPlayback(
                            source = source,
                            exactId = exactId,
                            title = offline.title.ifBlank { initialTitle },
                            streamUrl = offline.streamUrl,
                            mimeType = offline.mimeType,
                            durationSeconds = next.runtimeMinutes?.toLong()?.times(60L),
                            isLive = false,
                            externalSubtitles = offline.toExternalSubtitles(),
                            headers = offline.headers,
                            requestHeaders = offline.effectiveHeadersMap(),
                            providerId = "offline_cache",
                            seasonNumber = next.seasonNumber,
                            episodeNumber = next.episodeNumber,
                            fromCache = true,
                            standaloneAudioUrl = offline.effectiveLocalAudioUri(),
                            standaloneAudioLanguage = offline.audioLanguage,
                            isOfflinePlayback = true,
                        )
                        nextEpisodePreloadCache.put(key, offlinePlayback, isOffline = true)
                        _uiState.update { it.copy(nextEpisodePreResolved = true) }
                        return@launch
                    }

                    // 2. Otherwise pre-run StreamOrchestrator via PlaybackResolver
                    val resolver = playbackResolver ?: return@launch
                    val streamLookupId = if (source.supportsStreamAdapter && !exactId.startsWith("tt", ignoreCase = true)) {
                        resolvedImdbId
                            ?: resolveImdbIdForSubtitles()?.also { resolvedImdbId = it }
                            ?: exactId
                    } else {
                        exactId
                    }
                    val res = resolver.resolve(
                        source = source,
                        exactId = streamLookupId,
                        expectedDurationSeconds = next.runtimeMinutes?.toLong()?.times(60L),
                        seasonNumber = next.seasonNumber,
                        episodeNumber = next.episodeNumber,
                        forceRefresh = false,
                        preferredAudioLanguage = preferredAudioPref,
                        preferredProviderId = preferredProviderId,
                        excludeProviderIds = excludedProvidersForSession.toSet(),
                    )
                    if (res is PlaybackResolutionResult.Success) {
                        val normalized = if (res.playback.exactId.equals(streamLookupId, ignoreCase = true)) {
                            res.playback.copy(exactId = exactId)
                        } else {
                            res.playback
                        }
                        nextEpisodePreloadCache.put(key, normalized, isOffline = false)
                        _uiState.update { it.copy(nextEpisodePreResolved = true) }
                    }
                } catch (e: Exception) {
                    AppLogger.w("PlayerViewModel", "Background next-episode pre-resolve skipped", e)
                } finally {
                    if (inFlightPreResolveKey == key) inFlightPreResolveKey = null
                }
            }
        }
    }

    fun playNextEpisode() {
        if (source.isAnime) {
            val next = findNextAnimeEpisode() ?: return
            persistCurrentProgress(markCompleted = true)
            jumpToAnimeEpisode(next, alreadyPersisted = true)
        } else {
            val next = findNextEpisodeTarget() ?: return
            persistCurrentProgress(markCompleted = true)
            jumpToEpisode(next, alreadyPersisted = true)
        }
    }

    fun jumpToAnimeEpisode(episode: AnimeEpisode, alreadyPersisted: Boolean = false) {
        if (!alreadyPersisted) persistCurrentProgress()
        currentEpisodeNumber = episode.number
        currentAnimeEpisodeId = episode.episodeId
        currentEpisodeTitle = episode.title
        lastKnownPositionMs = 0L
        lastKnownDurationMs = 0L
        attemptedFallbackRecovery = false
        failedStreamUrlsForSession.clear()
        updateNextAnimeEpisodeIndicator()

        val preloadKey = NextEpisodePreloadCache.buildEpisodeKey(
            source = MediaSource.ANIME,
            exactId = anilistId.toString(),
            seasonNumber = null,
            episodeNumber = episode.number,
            animeAudioTrack = _uiState.value.animeAudioTrack,
        )
        val preResolved = nextEpisodePreloadCache.consumeIfValid(preloadKey)
        if (preResolved != null) {
            _uiState.update {
                it.copy(
                    seasonNumber = currentSeasonNumber,
                    episodeNumber = currentEpisodeNumber,
                    nextEpisodePreResolved = false,
                )
            }
            applyResolvedPlayback(
                playback = preResolved.playback,
                startPositionMs = 0L,
                playWhenReady = true,
            )
            refreshServerStatuses()
            return
        }
        resolveAndPrepare(forceRefresh = false, explicitStartPosMs = 0L)
    }

    fun jumpToEpisode(target: TvEpisode, alreadyPersisted: Boolean = false) {
        if (!alreadyPersisted) persistCurrentProgress()
        val switchedSeason = target.seasonNumber != currentSeasonNumber
        currentSeasonNumber = target.seasonNumber
        currentEpisodeNumber = target.episodeNumber
        currentEpisodeTitle = target.title
        lastKnownPositionMs = 0L
        lastKnownDurationMs = 0L
        attemptedFallbackRecovery = false
        failedStreamUrlsForSession.clear()
        if (switchedSeason) {
            loadSeasonEpisodeContext(target.seasonNumber)
        } else {
            updateNextEpisodeState()
        }

        val preloadKey = NextEpisodePreloadCache.buildEpisodeKey(
            source = source,
            exactId = exactId,
            seasonNumber = target.seasonNumber,
            episodeNumber = target.episodeNumber,
        )
        val preResolved = nextEpisodePreloadCache.consumeIfValid(preloadKey)
        if (preResolved != null) {
            _uiState.update {
                it.copy(
                    seasonNumber = currentSeasonNumber,
                    episodeNumber = currentEpisodeNumber,
                    nextEpisodePreResolved = false,
                )
            }
            applyResolvedPlayback(
                playback = preResolved.playback,
                startPositionMs = 0L,
                playWhenReady = true,
            )
            refreshServerStatuses()
            fetchFallbackSubtitlesIfNeeded(preResolved.playback)
            return
        }
        resolveAndPrepare(forceRefresh = false, explicitStartPosMs = 0L)
    }

    fun selectDrawerSeason(seasonNumber: Int) {
        loadSeasonEpisodeContext(seasonNumber)
    }

    private fun loadAnimeEpisodeCatalog(track: AnimeAudioTrack) {
        viewModelScope.launch {
            val epRes = animeRepository?.getEpisodes(anilistId, track)
            if (epRes is AnimeServiceResult.Success) {
                animeEpisodesForTrack = epRes.data
                _uiState.update { it.copy(animeEpisodes = animeEpisodesForTrack) }
                updateNextAnimeEpisodeIndicator()
            }
        }
    }

    private fun loadSeasonEpisodeContext(season: Int) {
        viewModelScope.launch {
            val repo = catalogRepository ?: return@launch
            val detailsRes = repo.getDetails(source, exactId)
            if (detailsRes is RepoResult.Success) {
                val seasonNums = detailsRes.data.seasons.map { it.seasonNumber }.filter { it > 0 }
                totalSeasonsCount = detailsRes.data.numberOfSeasons ?: seasonNums.size
                _uiState.update { it.copy(availableSeasons = seasonNums) }
            }
            val epRes = repo.getSeasonEpisodes(source, exactId, season)
            if (epRes is RepoResult.Success) {
                seasonEpisodes = epRes.data
                if (currentEpisodeTitle.isNullOrBlank() && season == currentSeasonNumber) {
                    currentEpisodeTitle = seasonEpisodes
                        .firstOrNull { it.episodeNumber == currentEpisodeNumber }
                        ?.title
                }
                _uiState.update { it.copy(seasonEpisodes = seasonEpisodes) }
                updateNextEpisodeState()
            }
        }
    }

    private fun findNextAnimeEpisode(): AnimeEpisode? {
        val current = currentEpisodeNumber ?: return null
        return animeEpisodesForTrack.firstOrNull { it.number == current + 1 }
            ?: animeEpisodesForTrack.firstOrNull { it.number > current }
    }

    private fun updateNextAnimeEpisodeIndicator() {
        val next = findNextAnimeEpisode()
        _uiState.update {
            it.copy(
                hasNextEpisode = next != null,
                nextEpisodeNumber = next?.number,
                nextEpisodeLabel = next?.let { ep -> "Episode ${ep.number} • ${ep.title}" },
            )
        }
    }

    private fun findNextEpisodeTarget(): TvEpisode? {
        val s = currentSeasonNumber ?: return null
        val e = currentEpisodeNumber ?: return null
        val nextInSeason = seasonEpisodes
            .filter { it.seasonNumber == s && it.episodeNumber > e }
            .minByOrNull { it.episodeNumber }
        if (nextInSeason != null) return nextInSeason
        val maxSeasons = totalSeasonsCount ?: return null
        if (s < maxSeasons) {
            return TvEpisode(
                seasonNumber = s + 1,
                episodeNumber = 1,
                title = "Episode 1",
            )
        }
        return null
    }

    private fun updateNextEpisodeState() {
        val next = findNextEpisodeTarget()
        _uiState.update {
            it.copy(
                hasNextEpisode = next != null,
                nextEpisodeNumber = next?.episodeNumber,
                nextEpisodeLabel = next?.let { ep -> "S${ep.seasonNumber} E${ep.episodeNumber} • ${ep.title}" },
            )
        }
    }

    fun togglePlayPause() {
        val player = _playerFlow.value ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekTo(positionMs: Long) {
        val player = _playerFlow.value
        if (_uiState.value.isLive) return
        val maxDur = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
        val clamped = positionMs.coerceIn(0L, maxDur)
        player?.seekTo(clamped)
        lastKnownPositionMs = clamped
        _uiState.update { it.copy(currentPositionMs = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        if (_uiState.value.isLive) return
        val current = _playerFlow.value?.currentPosition ?: lastKnownPositionMs
        seekTo(current + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        _playerFlow.value?.setPlaybackSpeed(clamped)
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun setTemporarySpeedBoost(active: Boolean) {
        val player = _playerFlow.value ?: return
        if (_uiState.value.isLive) return
        val target = if (active) 2.0f else _uiState.value.playbackSpeed
        player.setPlaybackSpeed(target)
    }

    fun disableSubtitles() {
        primaryOverlayCues = emptyList()
        val player = _playerFlow.value
        if (player != null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
        }
        _uiState.update {
            it.copy(
                selectedSubtitleLabel = null,
                primaryOverlayCueText = null,
            )
        }
        viewModelScope.launch { settingsStore?.savePreferredSubtitleLanguage(SubtitleLanguagePreference.OFF) }
    }

    fun selectEmbeddedSubtitle(option: EmbeddedSubtitleOption) {
        primaryOverlayCues = emptyList()
        val player = _playerFlow.value ?: return
        val groups = player.currentTracks.groups
        val group = groups.getOrNull(option.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        _uiState.update {
            it.copy(
                selectedSubtitleLabel = option.label,
                primaryOverlayCueText = null,
            )
        }
        val langCode = group.getTrackFormat(option.trackIndex).language
        val matched = SubtitleLanguagePreference.entries.firstOrNull { pref ->
            pref != SubtitleLanguagePreference.OFF &&
                (pref.matchesLanguage(langCode) || pref.matchesLanguage(option.label))
        }
        if (matched != null) {
            preferredSubtitlePref = matched
            viewModelScope.launch { settingsStore?.savePreferredSubtitleLanguage(matched) }
        }
    }

    fun updateSubtitleSize(size: SubtitleSizeOption) {
        _uiState.update { it.copy(subtitleStyle = it.subtitleStyle.copy(size = size)) }
        viewModelScope.launch { settingsStore?.saveSubtitleSize(size) }
    }

    fun updateSubtitleColor(color: SubtitleColorOption) {
        _uiState.update { it.copy(subtitleStyle = it.subtitleStyle.copy(color = color)) }
        viewModelScope.launch { settingsStore?.saveSubtitleColor(color) }
    }

    fun updateSubtitleBgOpacity(opacity: SubtitleBgOpacityOption) {
        _uiState.update { it.copy(subtitleStyle = it.subtitleStyle.copy(backgroundOpacity = opacity)) }
        viewModelScope.launch { settingsStore?.saveSubtitleBgOpacity(opacity) }
    }

    fun attachLocalSubtitle(uri: Uri, displayName: String) {
        val playback = resolvedPlayback ?: return
        val player = _playerFlow.value ?: return
        val lower = displayName.lowercase()
        val mimeType = when {
            lower.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            lower.endsWith(".ass") || lower.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }

        val resumePos = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.playWhenReady

        val localConfig = Media3Item.SubtitleConfiguration.Builder(uri)
            .setMimeType(mimeType)
            .setLabel(displayName)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT or C.SELECTION_FLAG_FORCED)
            .build()

        activeSubtitleConfigs = activeSubtitleConfigs.filterNot { it.uri == uri } + localConfig

        val updatedMediaItem = Media3Item.Builder()
            .setUri(Uri.parse(playback.streamUrl))
            .setMimeType(playback.mimeType)
            .setSubtitleConfigurations(activeSubtitleConfigs)
            .build()

        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()

        player.setMediaItem(updatedMediaItem, if (playback.isLive) C.TIME_UNSET else resumePos)
        player.prepare()
        player.playWhenReady = wasPlaying

        _uiState.update {
            it.copy(
                localSubtitleName = displayName,
                selectedSubtitleLabel = displayName,
            )
        }
    }

    fun onHostStop(isInPipMode: Boolean, isChangingConfigurations: Boolean) {
        if (isInPipMode || isChangingConfigurations || _uiState.value.isAudioOnlyBackground) return
        persistCurrentProgress()
        releaseExoPlayer()
        playerReleasedByStop = true
    }

    fun onHostStart() {
        if (playerReleasedByStop) {
            val playback = resolvedPlayback ?: return
            prepareSingleExoPlayer(playback, startPositionMs = lastKnownPositionMs)
        }
    }

    fun onHostDestroy(isChangingConfigurations: Boolean) {
        if (isChangingConfigurations) return
        persistCurrentProgress()
        releaseExoPlayer()
        playerReleasedByStop = true
    }

    private fun refreshEmbeddedTracks(tracks: Tracks) {
        val subtitleOptions = mutableListOf<EmbeddedSubtitleOption>()
        val audioOptions = mutableListOf<EmbeddedAudioOption>()
        val videoOptions = mutableListOf<EmbeddedVideoQualityOption>()
        var selectedSubLabel: String? = null

        tracks.groups.forEachIndexed { groupIndex, group ->
            when (group.type) {
                C.TRACK_TYPE_VIDEO -> {
                    for (trackIndex in 0 until group.length) {
                        if (!group.isTrackSupported(trackIndex)) continue
                        val format = group.getTrackFormat(trackIndex)
                        val height = format.height
                        if (height <= 0) continue
                        val bitrateKbps = format.bitrate.takeIf { it > 0 }?.div(1000)
                        val bitrateSuffix = bitrateKbps?.let { kbps ->
                            if (kbps >= 1000) {
                                String.format(Locale.US, " • %.1f Mbps", kbps / 1000.0)
                            } else {
                                " • $kbps kbps"
                            }
                        }.orEmpty()
                        videoOptions.add(
                            EmbeddedVideoQualityOption(
                                id = "${groupIndex}_$trackIndex",
                                label = "${height}p$bitrateSuffix",
                                width = format.width.coerceAtLeast(0),
                                height = height,
                                bitrateKbps = bitrateKbps,
                                groupIndex = groupIndex,
                                trackIndex = trackIndex,
                                selected = explicitVideoTrackSelected && group.isTrackSelected(trackIndex),
                            ),
                        )
                    }
                }

                C.TRACK_TYPE_TEXT -> {
                    for (trackIndex in 0 until group.length) {
                        val format = group.getTrackFormat(trackIndex)
                        val label = format.label
                            ?: format.language?.uppercase()
                            ?: "Subtitle ${subtitleOptions.size + 1}"
                        val isSelected = group.isTrackSelected(trackIndex)
                        if (isSelected) selectedSubLabel = label
                        subtitleOptions.add(
                            EmbeddedSubtitleOption(
                                id = "${groupIndex}_$trackIndex",
                                label = label,
                                groupIndex = groupIndex,
                                trackIndex = trackIndex,
                                selected = isSelected,
                            ),
                        )
                    }
                }

                C.TRACK_TYPE_AUDIO -> {
                    for (trackIndex in 0 until group.length) {
                        val format = group.getTrackFormat(trackIndex)
                        val langCode = format.language
                        val label = format.label
                            ?: langCode?.uppercase()
                            ?: "Audio ${audioOptions.size + 1}"
                        audioOptions.add(
                            EmbeddedAudioOption(
                                id = "${groupIndex}_$trackIndex",
                                label = label,
                                languageCode = langCode,
                                groupIndex = groupIndex,
                                trackIndex = trackIndex,
                                selected = group.isTrackSelected(trackIndex),
                            ),
                        )
                    }
                }
            }
        }

        val sortedVideoTracks = videoOptions
            .sortedWith(compareByDescending<EmbeddedVideoQualityOption> { it.height }.thenByDescending { it.bitrateKbps ?: 0 })
            .distinctBy { it.height }

        if (!appliedInitialAudioTrackPreference &&
            !source.isAnime &&
            preferredAudioPref != AudioLanguagePreference.AUTO &&
            audioOptions.size > 1
        ) {
            appliedInitialAudioTrackPreference = true
            val match = audioOptions.firstOrNull { opt ->
                preferredAudioPref.matchesLanguage(opt.languageCode) ||
                    preferredAudioPref.matchesLanguage(opt.label)
            }
            if (match != null && !match.selected) {
                selectEmbeddedAudioTrack(match)
            }
        }

        if (!appliedInitialSubtitleTrackPreference &&
            preferredSubtitlePref != SubtitleLanguagePreference.OFF &&
            subtitleOptions.isNotEmpty() &&
            primaryOverlayCues.isEmpty()
        ) {
            appliedInitialSubtitleTrackPreference = true
            val subMatch = subtitleOptions.firstOrNull { opt ->
                val trackLang = tracks.groups.getOrNull(opt.groupIndex)
                    ?.getTrackFormat(opt.trackIndex)
                    ?.language
                preferredSubtitlePref.matchesLanguage(trackLang) ||
                    preferredSubtitlePref.matchesLanguage(opt.label)
            }
            if (subMatch != null && !subMatch.selected) {
                selectEmbeddedSubtitle(subMatch)
                selectedSubLabel = subMatch.label
            }
        }

        _uiState.update {
            it.copy(
                embeddedVideoTracks = sortedVideoTracks,
                embeddedAudioTracks = audioOptions,
                embeddedSubtitles = subtitleOptions,
                selectedSubtitleLabel = selectedSubLabel
                    ?: if (primaryOverlayCues.isNotEmpty() || it.localSubtitleName != null) it.selectedSubtitleLabel else null,
            )
        }
    }

    private fun startTickers() {
        if (uiTickerJob?.isActive != true) {
            uiTickerJob = viewModelScope.launch {
                while (isActive) {
                    val player = _playerFlow.value
                    if (player != null) {
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        val buffered = player.bufferedPosition.coerceAtLeast(0L)
                        val rawDuration = player.duration
                        if (evaluateRuntimeStreamDuration(
                                positionMs = pos,
                                rawDurationMs = rawDuration,
                                isPlayingOrReady = player.isPlaying || player.playbackState == Player.STATE_READY,
                            )
                        ) {
                            delay(500L)
                            continue
                        }
                        val dur = rawDuration.takeIf { it != C.TIME_UNSET && it > 0L }
                            ?: lastKnownDurationMs
                        lastKnownPositionMs = pos
                        lastKnownDurationMs = dur
                        _uiState.update {
                            it.copy(
                                currentPositionMs = pos,
                                bufferedPositionMs = buffered,
                                durationMs = dur,
                                activeStreamUrl = resolvedPlayback?.streamUrl,
                            )
                        }
                        if (player.isPlaying) {
                            evaluateAutoSkipAtPosition(pos)
                            maybePreResolveNextEpisode(positionMs = pos, durationMs = dur)
                            evaluatePostWatchReactionPrompt(posMs = pos, durationMs = dur)
                            // A-B Repeat Loop enforcement
                            val ab = _uiState.value.abRepeat
                            if (ab.shouldLoopBackToA(pos)) {
                                ab.pointAMs?.let { player.seekTo(it) }
                            }
                        }
                        // Zero-restart primary & secondary bilingual subtitle cue updates
                        if (primaryOverlayCues.isNotEmpty() || secondaryOverlayCues.isNotEmpty()) {
                            updateZeroRestartSubtitleCues(pos)
                        }
                        // Sleep Timer countdown
                        val deadline = sleepTimerDeadlineMs
                        if (deadline != null) {
                            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
                            if (remaining == 0L) {
                                sleepTimerDeadlineMs = null
                                player.pause()
                                _uiState.update {
                                    it.copy(
                                        sleepTimerOption = SleepTimerOption.OFF,
                                        sleepTimerRemainingMs = null,
                                        snackbarMessage = "Sleep timer paused playback",
                                    )
                                }
                            } else {
                                _uiState.update { it.copy(sleepTimerRemainingMs = remaining) }
                            }
                        }
                    }
                    delay(500L)
                }
            }
        }

        if (saveProgressJob?.isActive != true) {
            saveProgressJob = viewModelScope.launch {
                while (isActive) {
                    delay(5_000L)
                    if (_playerFlow.value?.isPlaying == true) {
                        persistCurrentProgress()
                    }
                }
            }
        }
    }

    private fun persistCurrentProgress(
        explicitPosMs: Long? = null,
        playerOverride: ExoPlayer? = null,
        markCompleted: Boolean = false,
    ) {
        val player = playerOverride ?: _playerFlow.value
        val pos = explicitPosMs ?: player?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        val dur = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }
            ?: lastKnownDurationMs.takeIf { it > 0L }
            ?: (mediaItemForLibrary?.durationSeconds?.times(1000L) ?: 0L)
        lastKnownPositionMs = pos
        lastKnownDurationMs = dur
        val seq = progressPersistSeq.incrementAndGet()

        if (source.isAnime) {
            val repo = animeRepository ?: return
            val epNum = (currentEpisodeNumber ?: 1).coerceAtLeast(1)
            val epId = currentAnimeEpisodeId
            val epTitleSnap = currentEpisodeTitle.orEmpty()
            val nextAnimeEp = findNextAnimeEpisode()
            val itemSnapshot = animeItemForCollection
            persistProgressJob?.cancel()
            persistProgressJob = viewModelScope.launch {
                progressPersistMutex.withLock {
                    if (seq != progressPersistSeq.get()) return@withLock
                    repo.recordEpisodeProgress(
                        item = itemSnapshot,
                        episodeNumber = epNum,
                        episodeId = epId,
                        positionMs = pos,
                        durationMs = dur,
                        episodeTitle = epTitleSnap,
                        markCompleted = markCompleted,
                        nextEpisodeId = nextAnimeEp?.episodeId,
                    )
                }
            }
            return
        }

        val item = mediaItemForLibrary ?: return
        val libRepo = libraryRepository ?: return
        val nextTarget = if (source.isSeries) findNextEpisodeTarget() else null
        val isFinalEpisode = source.isSeries && nextTarget == null && seasonEpisodes.isNotEmpty()
        val seasonSnap = currentSeasonNumber
        val episodeSnap = currentEpisodeNumber
        val episodeTitleSnap = currentEpisodeTitle
        persistProgressJob?.cancel()
        persistProgressJob = viewModelScope.launch {
            progressPersistMutex.withLock {
                if (seq != progressPersistSeq.get()) return@withLock
                libRepo.savePlaybackProgress(
                    item = item,
                    positionMs = pos,
                    durationMs = dur,
                    seasonNumber = seasonSnap,
                    episodeNumber = episodeSnap,
                    episodeTitle = episodeTitleSnap,
                    isFinalEpisode = isFinalEpisode,
                    markCompleted = markCompleted,
                    nextSeasonNumber = nextTarget?.seasonNumber,
                    nextEpisodeNumber = nextTarget?.episodeNumber,
                )
            }
        }
    }

    private fun releaseExoPlayer() {
        uiTickerJob?.cancel()
        saveProgressJob?.cancel()
        fallbackSubtitleJob?.cancel()
        skipSegmentsJob?.cancel()
        nextEpisodePreResolveJob?.cancel()
        inFlightPreResolveKey = null
        undoToastJob?.cancel()
        bufferingStallWatchdogJob?.cancel()
        audioDspController.release()
        val player = _playerFlow.value
        if (OmniAudioSessionBridge.activePlayer === player) {
            OmniAudioSessionBridge.activePlayer = null
        }
        player?.removeListener(playerListener)
        player?.release()
        _playerFlow.value = null
        activeMediaSourceFactory = null
    }

    override fun onCleared() {
        persistCurrentProgress()
        val recRepo = recommendationRepository
        val pos = lastKnownPositionMs
        val dur = lastKnownDurationMs
        if (recRepo != null && !source.isLive && pos > 0L) {
            val mediaKey = "${source.name}:$exactId"
            val genresHint = _uiState.value.genres.joinToString(" ")
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                recRepo.recordPlaybackOutcome(
                    mediaKey = mediaKey,
                    genresHint = genresHint,
                    positionMs = pos,
                    durationMs = dur,
                )
            }
        }
        reconnectJob?.cancel()
        connectivityMonitor.stop()
        watchPartySyncJob?.cancel()
        onlineSubtitleSearchJob?.cancel()
        watchPartyEngine.leaveRoom()
        lanCastBridge.stop()
        if (_uiState.value.isAudioOnlyBackground) {
            OmniAudioSessionBridge.stopAudioBackgroundService(appContext)
        }
        releaseExoPlayer()
        super.onCleared()
    }

    private fun formatPlayerTitle(
        baseTitle: String,
        isAnime: Boolean,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
    ): String {
        if (isAnime && episode != null) {
            return "$baseTitle • Ep $episode"
        }
        if (season == null || episode == null) return baseTitle
        val code = "S${season} E${episode}"
        return if (!episodeTitle.isNullOrBlank()) "$baseTitle • $code: $episodeTitle" else "$baseTitle • $code"
    }

    companion object {
        const val SKIP_INTRO_DELTA_MS = 85_000L
        const val AUTO_SKIP_UNDO_TOAST_MS = 3_000L
        const val BUFFERING_STALL_FAILOVER_MS = 10_000L
        const val ZERO_DURATION_GUARD_MIN_POSITION_MS = 3_000L
        const val MIRROR_SERVER_PREFIX = "mirror:"
        const val FINDING_STREAM_STATUS_TEXT = "Finding best stream…"
        const val SWITCHING_BACKUP_STREAM_TOAST = "Switching to backup stream…"

        @Suppress("DEPRECATION")
        fun isDeviceOnline(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm == null) {
                    AppLogger.w("PlayerViewModel", "ConnectivityManager unavailable; reporting offline")
                    return false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val network = cm.activeNetwork ?: return false
                    val caps = cm.getNetworkCapabilities(network) ?: return false
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                } else {
                    cm.activeNetworkInfo?.isConnected == true
                }
            } catch (e: Exception) {
                AppLogger.w("PlayerViewModel", "Connectivity check failed; reporting offline", e)
                false
            }
        }
    }

    private fun reactionMediaKey(): String = if (source.isAnime) {
        "ANIME:$anilistId"
    } else {
        "${source.name}:$exactId"
    }

    private fun evaluatePostWatchReactionPrompt(posMs: Long, durationMs: Long) {
        if (source.isLive || postWatchPromptDismissed || recommendationRepository == null) return
        if (_uiState.value.selectedReaction != null || _uiState.value.showPostWatchReactionPrompt) return
        if (durationMs > 0L && (posMs.toDouble() / durationMs.toDouble()) >= 0.85) {
            _uiState.update { it.copy(showPostWatchReactionPrompt = true) }
        }
    }

    fun dismissPostWatchReactionPrompt() {
        postWatchPromptDismissed = true
        _uiState.update { it.copy(showPostWatchReactionPrompt = false) }
    }

    fun togglePlayerReaction(reaction: ContentReactionType) {
        val repo = recommendationRepository ?: return
        val state = _uiState.value
        val mediaType = when {
            source.isAnime -> "ANIME"
            source.isSeries -> "SERIES"
            else -> "MOVIE"
        }
        val title = state.baseTitle.ifBlank { initialTitle }
        val language = when {
            source.isAnime -> "Japanese"
            else -> mediaItemForLibrary?.originalLanguage.orEmpty()
        }
        val studioOrCast = when {
            source.isAnime -> animeItemForCollection.studio.orEmpty()
            else -> mediaItemForLibrary?.subtitle.orEmpty()
        }
        viewModelScope.launch {
            val saved = repo.toggleReaction(
                mediaId = reactionMediaKey(),
                mediaType = mediaType,
                title = title,
                reaction = reaction,
                genres = state.genres,
                language = language,
                studioOrCast = studioOrCast,
            )
            postWatchPromptDismissed = true
            _uiState.update {
                it.copy(
                    selectedReaction = saved,
                    showPostWatchReactionPrompt = false,
                )
            }
        }
    }

    class Factory(
        private val appContext: Context,
        private val mediaHttpClient: OkHttpClient,
        private val playbackResolver: PlaybackResolver?,
        private val catalogRepository: CatalogRepository?,
        private val libraryRepository: LibraryRepository?,
        private val request: PlaybackRequest,
        private val settingsStore: SecureSettingsStore? = null,
        private val animeRepository: AnimeRepository? = null,
        private val offlineDownloadRepository: OfflineDownloadRepository? = null,
        private val offlineCache: Cache? = null,
        private val openSubtitlesClient: OpenSubtitlesV3Client? = null,
        private val stremioAddonProvidersSupplier: (suspend () -> List<StremioAddonProvider>)? = null,
        private val skipSegmentsRepository: SkipSegmentsRepository? = null,
        private val onlineSubtitleSearchRepository: OnlineSubtitleSearchRepository? = null,
        private val recommendationRepository: RecommendationRepository? = null,
        private val mirrorHealthScorer: MirrorHealthScorer? = null,
        private val hostHeaderRulesProvider: ((String) -> Map<String, String>)? = null,
        private val pipActionController: PipActionController? = null,
        private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build(),
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = PlayerViewModel(
            appContext = appContext,
            mediaHttpClient = mediaHttpClient,
            playbackResolver = playbackResolver,
            catalogRepository = catalogRepository,
            libraryRepository = libraryRepository,
            request = request,
            settingsStore = settingsStore,
            animeRepository = animeRepository,
            offlineDownloadRepository = offlineDownloadRepository,
            offlineCache = offlineCache,
            openSubtitlesClient = openSubtitlesClient,
            stremioAddonProvidersSupplier = stremioAddonProvidersSupplier,
            skipSegmentsRepository = skipSegmentsRepository,
            onlineSubtitleSearchRepository = onlineSubtitleSearchRepository,
            recommendationRepository = recommendationRepository,
            mirrorHealthScorer = mirrorHealthScorer,
            hostHeaderRulesProvider = hostHeaderRulesProvider,
            pipActionController = pipActionController,
            moshi = moshi,
        ) as T
    }
}

/**
 * Pure helper computing Media3 [androidx.media3.common.TrackSelectionParameters] for an active
 * [VideoQualityOption] combined with any Mobile Data Saver cellular cap.
 */
internal fun buildQualityTrackSelectionParameters(
    current: androidx.media3.common.TrackSelectionParameters,
    option: VideoQualityOption,
    mobileDataSaverCapHeight: Int?,
): androidx.media3.common.TrackSelectionParameters {
    val builder = current.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)

    val effectiveHeight = when {
        option.maxHeight != null && mobileDataSaverCapHeight != null ->
            minOf(option.maxHeight, mobileDataSaverCapHeight)
        option.maxHeight != null -> option.maxHeight
        mobileDataSaverCapHeight != null -> mobileDataSaverCapHeight
        else -> null
    }

    if (effectiveHeight == null) {
        builder.clearVideoSizeConstraints()
    } else {
        val effectiveWidth = when {
            option.maxHeight != null && effectiveHeight == option.maxHeight && option.maxWidth != null ->
                option.maxWidth
            else -> com.example.core.MobileDataSaverPolicy.maxWidthForHeightCap(effectiveHeight)
        }
        builder.setMaxVideoSize(effectiveWidth, effectiveHeight)
    }
    return builder.build()
}
