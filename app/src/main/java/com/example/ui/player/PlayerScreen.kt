package com.example.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.OpenableColumns
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.domain.model.MediaItem
import com.example.ui.components.PostWatchReactionPrompt
import com.example.ui.download.DownloadPickerBottomSheet
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.rememberAmbientWashColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single unified PlayerScreen used by Archive.org, IPTV-org live TV, offline downloads,
 * local device files, direct HTTPS links, series, and anime.
 *
 * Uses a single `movableContentOf` ExoPlayer surface so Portrait, Fullscreen Landscape,
 * Floating Mini-Player, rotation, and Picture-in-Picture never restart playback.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel,
    presentationMode: WatchPresentationMode,
    isInPipMode: Boolean,
    pendingWatchPartyCode: String? = null,
    onConsumePendingWatchPartyCode: () -> Unit = {},
    onPlayerPlayingStateChanged: (Boolean) -> Unit,
    onModeChanged: (WatchPresentationMode) -> Unit,
    onSelectUpNextItem: (MediaItem) -> Unit = {},
    onCloseSession: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val exoPlayer by viewModel.playerFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() }
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val effectiveMode = if (isInPipMode) WatchPresentationMode.FULLSCREEN else presentationMode

    var controlsVisible by remember { mutableStateOf(true) }
    var isScreenLocked by remember { mutableStateOf(false) }
    var unlockButtonVisible by remember { mutableStateOf(false) }
    var seekFeedbackText by remember { mutableStateOf<String?>(null) }

    var showQualityDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showAudioSubtitleSheet by remember { mutableStateOf(false) }
    var showMoreOptionsSheet by remember { mutableStateOf(false) }
    var showWatchPartySheet by remember { mutableStateOf(false) }
    var showFullscreenSideDrawer by remember { mutableStateOf(false) }
    var showFullscreenPartyChat by remember { mutableStateOf(false) }
    var settingsInitialPage by remember { mutableStateOf(PlayerSettingsPage.MAIN) }
    var pendingJoinCodeInput by remember { mutableStateOf("") }
    var dismissedNextEpKey by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    val settingsAudioChoices = remember(
        state.isAnime,
        state.animeAudioTrack,
        state.audioVariants,
        state.activeAudioVariantId,
        state.embeddedAudioTracks,
    ) {
        buildList<OttAudioChoice> {
            if (state.isAnime) {
                add(OttAudioChoice.AnimeMode(AnimeAudioTrack.HINDI, "Hindi (DUB)", state.animeAudioTrack == AnimeAudioTrack.HINDI))
                add(OttAudioChoice.AnimeMode(AnimeAudioTrack.DUB, "English (DUB)", state.animeAudioTrack == AnimeAudioTrack.DUB))
                add(OttAudioChoice.AnimeMode(AnimeAudioTrack.SUB, "Japanese (SUB)", state.animeAudioTrack == AnimeAudioTrack.SUB))
            }
            state.audioVariants.forEach { variant ->
                add(OttAudioChoice.ProviderVariant(variant, state.activeAudioVariantId == variant.id))
            }
            state.embeddedAudioTracks.forEach { track ->
                add(OttAudioChoice.Embedded(track))
            }
        }
    }

    val ambientGlowColor = rememberAmbientWashColor(
        imageUrl = state.posterUrl,
        fallback = MaterialTheme.colorScheme.secondary,
    )

    LaunchedEffect(pendingWatchPartyCode) {
        if (!pendingWatchPartyCode.isNullOrBlank()) {
            pendingJoinCodeInput = pendingWatchPartyCode
            showWatchPartySheet = true
            onConsumePendingWatchPartyCode()
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        if (state.snackbarMessage != null) {
            delay(2_600L)
            viewModel.clearSnackbarMessage()
        }
    }

    LaunchedEffect(state.isPlaying) { onPlayerPlayingStateChanged(state.isPlaying) }
    DisposableEffect(Unit) { onDispose { onPlayerPlayingStateChanged(false) } }

    DisposableEffect(activity, effectiveMode) {
        if (effectiveMode != WatchPresentationMode.MINI_PLAYER) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    DisposableEffect(activity, effectiveMode, isInPipMode) {
        val act = activity
        if (act != null) {
            val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
            if (effectiveMode == WatchPresentationMode.FULLSCREEN && !isInPipMode) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            val a = activity ?: return@onDispose
            if (effectiveMode == WatchPresentationMode.FULLSCREEN) {
                a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(a.window, a.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    DisposableEffect(lifecycleOwner, isInPipMode) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.onHostStop(
                    isInPipMode = isInPipMode,
                    isChangingConfigurations = activity?.isChangingConfigurations == true,
                )
                Lifecycle.Event.ON_START -> viewModel.onHostStart()
                Lifecycle.Event.ON_DESTROY -> viewModel.onHostDestroy(
                    isChangingConfigurations = activity?.isChangingConfigurations == true,
                )
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(controlsVisible, state.isPlaying, isScreenLocked, effectiveMode) {
        if (controlsVisible && state.isPlaying && !isScreenLocked && effectiveMode != WatchPresentationMode.MINI_PLAYER) {
            delay(3_500L)
            controlsVisible = false
        }
    }

    LaunchedEffect(seekFeedbackText) {
        if (seekFeedbackText != null) {
            delay(750L)
            seekFeedbackText = null
        }
    }

    BackHandler(enabled = effectiveMode != WatchPresentationMode.MINI_PLAYER) {
        when (effectiveMode) {
            WatchPresentationMode.FULLSCREEN -> {
                showFullscreenSideDrawer = false
                showFullscreenPartyChat = false
                onModeChanged(WatchPresentationMode.PORTRAIT)
            }
            WatchPresentationMode.PORTRAIT -> onModeChanged(WatchPresentationMode.MINI_PLAYER)
            WatchPresentationMode.MINI_PLAYER -> Unit
        }
    }

    val subtitlePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = queryFileName(context, uri)?.ifBlank { null } ?: "Local Subtitle"
            viewModel.attachLocalSubtitle(uri, name)
        }
    }

    val triggerPip: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                activity.enterPictureInPictureMode(params)
            }
        }
    }

    val captureScreenshot: () -> Unit = {
        val pv = playerViewRef
        if (pv == null) {
            viewModel.showTransientMessage("Video surface not ready")
        } else {
            FrameScreenshotCapturer.captureFrameBitmap(pv) { bmp ->
                if (bmp == null) {
                    viewModel.showTransientMessage("Unable to capture frame")
                } else {
                    scope.launch {
                        when (val res = FrameScreenshotCapturer.saveBitmapToPictures(context, bmp, state.title)) {
                            is ScreenshotResult.Saved ->
                                viewModel.showTransientMessage("Saved to Pictures/OmniStream/${res.displayName}")
                            is ScreenshotResult.Failed ->
                                viewModel.showTransientMessage("Screenshot failed")
                        }
                    }
                }
            }
        }
    }

    val sharedVideoSurface = remember {
        movableContentOf<Modifier> { slotModifier ->
            Box(
                modifier = slotModifier.background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                val aspectMod = state.aspectRatioMode.forcedAspectRatio?.let { ratio ->
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio)
                } ?: Modifier.fillMaxSize()

                val trailerId = state.fallbackTrailerYoutubeId
                if (state.isPlayingTrailer && !trailerId.isNullOrBlank()) {
                    OttOfficialTrailerPlayer(
                        youtubeVideoId = trailerId,
                        title = state.title.ifBlank { state.baseTitle },
                        onBack = {
                            if (effectiveMode == WatchPresentationMode.FULLSCREEN) {
                                onModeChanged(WatchPresentationMode.PORTRAIT)
                            } else {
                                onCloseSession()
                            }
                        },
                        applyTopSafePadding = effectiveMode == WatchPresentationMode.FULLSCREEN,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (exoPlayer != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                useController = false
                                keepScreenOn = true
                                resizeMode = state.aspectRatioMode.resizeMode
                                player = exoPlayer
                                SubtitleStyleApplier.applyToPlayerView(this, state.subtitleStyle)
                                state.videoCalibration.applyToViewIfSupported(this)
                                playerViewRef = this
                            }
                        },
                        update = { view ->
                            if (view.player !== exoPlayer) view.player = exoPlayer
                            if (view.resizeMode != state.aspectRatioMode.resizeMode) {
                                view.resizeMode = state.aspectRatioMode.resizeMode
                            }
                            SubtitleStyleApplier.applyToPlayerView(view, state.subtitleStyle)
                            state.videoCalibration.applyToViewIfSupported(view)
                            playerViewRef = view
                        },
                        modifier = aspectMod,
                    )
                }

                if (state.videoCalibration.nightWarmth > 0.01f && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFFFF9800).copy(alpha = state.videoCalibration.nightWarmth * 0.24f)),
                    )
                }

                if (state.isAudioOnlyBackground) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC090B10))
                            .padding(16.dp),
                    ) {
                        Spacer(modifier = Modifier.weight(1f))
                        Icon(
                            imageVector = OmniIcons.Headphones,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = stringResource(R.string.player_audio_only_bg),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }

                if (effectiveMode != WatchPresentationMode.MINI_PLAYER &&
                    (!state.primaryOverlayCueText.isNullOrBlank() || !state.secondaryOverlayCueText.isNullOrBlank())
                ) {
                    DualSubtitleOverlay(
                        primaryText = state.primaryOverlayCueText,
                        secondaryText = state.secondaryOverlayCueText,
                        style = state.subtitleStyle,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }

                if (state.watchParty.emojiBursts.isNotEmpty() && effectiveMode != WatchPresentationMode.MINI_PLAYER) {
                    WatchPartyEmojiBurstOverlay(
                        bursts = state.watchParty.emojiBursts,
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }
        }
    }

    val currentEpisodeKey = "${state.seasonNumber}_${state.episodeNumber}"
    val remainingMs = if (state.durationMs > 0L) (state.durationMs - state.currentPositionMs).coerceAtLeast(0L) else Long.MAX_VALUE
    val showNextEpCountdown = effectiveMode == WatchPresentationMode.FULLSCREEN &&
        !isInPipMode &&
        !state.isLive &&
        state.hasNextEpisode &&
        state.error == null &&
        remainingMs in 1_000L..10_000L &&
        dismissedNextEpKey != currentEpisodeKey

    when (effectiveMode) {
        WatchPresentationMode.MINI_PLAYER -> {
            FloatingMiniPlayerBar(
                title = state.title.ifBlank { state.baseTitle },
                subtitle = state.activeServerDisplayName ?: state.selectedQualityLabel,
                isPlaying = state.isPlaying,
                positionMs = state.currentPositionMs,
                durationMs = state.durationMs,
                videoPreviewContent = { mod -> sharedVideoSurface(mod) },
                onExpand = { onModeChanged(WatchPresentationMode.PORTRAIT) },
                onTogglePlayPause = viewModel::togglePlayPause,
                onClose = onCloseSession,
                modifier = modifier,
            )
        }

        WatchPresentationMode.PORTRAIT -> {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
                    .testTag("watch_screen_portrait_root"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (state.error != null) {
                                Modifier
                                    .defaultMinSize(minHeight = 220.dp)
                                    .wrapContentHeight()
                            } else {
                                Modifier.aspectRatio(16f / 9f)
                            },
                        )
                        .clipToBounds()
                        .background(Color.Black),
                ) {
                    sharedVideoSurface(
                        if (state.error != null) Modifier.matchParentSize() else Modifier.fillMaxSize(),
                    )

                    if (state.error == null && !state.isPlayingTrailer) {
                        OttPlayerGestureLayer(
                            activity = activity,
                            isLocked = false,
                            isLive = state.isLive,
                            isInPipMode = false,
                            isPortraitMode = true,
                            currentPositionMs = state.currentPositionMs,
                            durationMs = state.durationMs,
                            currentVolumeBoostPercent = state.audioDsp.volumeBoostPercent,
                            onSingleTap = { controlsVisible = !controlsVisible },
                            onDoubleTapSeek = { deltaMs, label ->
                                viewModel.seekBy(deltaMs)
                                seekFeedbackText = label
                            },
                            onCenterDoubleTap = viewModel::togglePlayPause,
                            onBoostSpeedChanged = viewModel::setTemporarySpeedBoost,
                            onSwipeDownMinimize = { onModeChanged(WatchPresentationMode.MINI_PLAYER) },
                        )
                    }

                    if (state.isResolving || state.isBuffering || state.isRecoveringStream || state.isReconnecting) {
                        PlayerLoadingStatusOverlay(
                            isReconnecting = state.isReconnecting,
                            loadingStatusText = state.loadingStatusText,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }

                    if (state.error != null) {
                        OttStreamUnavailableCard(
                            onRetry = { viewModel.resolveAndPrepare(forceRefresh = true) },
                            onBack = onCloseSession,
                            isOffline = state.isOfflineError,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(vertical = 10.dp),
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = controlsVisible && state.error == null && !state.isPlayingTrailer,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        CompactPortraitPlayerHud(
                            state = state,
                            onMinimize = { onModeChanged(WatchPresentationMode.MINI_PLAYER) },
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onRewind = {
                                viewModel.seekBy(-10_000L)
                                seekFeedbackText = "-10s"
                            },
                            onForward = {
                                viewModel.seekBy(10_000L)
                                seekFeedbackText = "+10s"
                            },
                            onSeekTo = viewModel::seekTo,
                            onOpenQuality = { showQualityDialog = true },
                            onOpenSpeed = { showSpeedDialog = true },
                            onOpenCast = {
                                if (!CastAndExternalPlayerBridge.openCastSettings(context)) {
                                    viewModel.showTransientMessage("Cast settings unavailable")
                                }
                            },
                            onOpenMoreOptions = { showMoreOptionsSheet = true },
                            onEnterFullscreen = { onModeChanged(WatchPresentationMode.FULLSCREEN) },
                        )
                    }

                    val portraitSkipPill = resolveActiveFloatingSkipPill(state)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = portraitSkipPill != null && state.error == null && !state.isPlayingTrailer && !state.isResolving,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = if (controlsVisible) 52.dp else 14.dp),
                    ) {
                        portraitSkipPill?.let { action ->
                            FloatingSmartSkipPill(
                                action = action,
                                onSkipSegment = viewModel::skipSegment,
                                onSkipIntroFallback = {
                                    if (!viewModel.skipIntro()) seekFeedbackText = "+85s"
                                },
                                onNextEpisode = viewModel::playNextEpisode,
                            )
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.autoSkipUndoToast != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 12.dp, bottom = if (controlsVisible) 52.dp else 14.dp),
                    ) {
                        state.autoSkipUndoToast?.let { toast ->
                            OttAutoSkipUndoToast(
                                segmentLabel = toast.segmentLabel,
                                onUndo = viewModel::undoLastAutoSkip,
                            )
                        }
                    }

                    if (seekFeedbackText != null) {
                        Surface(
                            color = Color(0xBB090B10),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.align(Alignment.Center),
                        ) {
                            Text(
                                text = seekFeedbackText.orEmpty(),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    PortraitWatchMetadataContent(
                        state = state,
                        ambientGlowColor = ambientGlowColor,
                        onToggleMyList = viewModel::toggleMyList,
                        onDownload = viewModel::openDownloadPicker,
                        onOpenAudioSubtitles = {
                            viewModel.searchOnlineSubtitles(state.baseTitle.ifBlank { state.title })
                            showAudioSubtitleSheet = true
                        },
                        onOpenWatchParty = { showWatchPartySheet = true },
                        onOpenMoreOptions = { showMoreOptionsSheet = true },
                        onOpenSwitchServer = {},
                        onSelectSeason = viewModel::selectDrawerSeason,
                        onSelectSeriesEpisode = viewModel::jumpToEpisode,
                        onSelectAnimeEpisode = viewModel::jumpToAnimeEpisode,
                        onSelectUpNextItem = onSelectUpNextItem,
                    )

                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.showPostWatchReactionPrompt && !isInPipMode && state.error == null && !state.isPlayingTrailer,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                    ) {
                        PostWatchReactionPrompt(
                            title = state.baseTitle.ifBlank { state.title },
                            selectedReaction = state.selectedReaction,
                            onSelectReaction = viewModel::togglePlayerReaction,
                            onDismiss = viewModel::dismissPostWatchReactionPrompt,
                            modifier = Modifier.widthIn(max = 460.dp),
                        )
                    }

                    if (!state.snackbarMessage.isNullOrBlank()) {
                        Surface(
                            color = Color(0xE6141824),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 20.dp, start = 20.dp, end = 20.dp),
                        ) {
                            Text(
                                text = state.snackbarMessage.orEmpty(),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        WatchPresentationMode.FULLSCREEN -> {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .testTag("watch_screen_fullscreen_root"),
            ) {
                sharedVideoSurface(Modifier.fillMaxSize())

                if (state.error == null && !state.isPlayingTrailer) {
                    OttPlayerGestureLayer(
                        activity = activity,
                        isLocked = isScreenLocked,
                        isLive = state.isLive,
                        isInPipMode = isInPipMode,
                        isPortraitMode = false,
                        currentPositionMs = state.currentPositionMs,
                        durationMs = state.durationMs,
                        currentVolumeBoostPercent = state.audioDsp.volumeBoostPercent,
                        onSingleTap = {
                            if (isScreenLocked) {
                                unlockButtonVisible = !unlockButtonVisible
                            } else {
                                controlsVisible = !controlsVisible
                            }
                        },
                        onDoubleTapSeek = { deltaMs, label ->
                            viewModel.seekBy(deltaMs)
                            seekFeedbackText = label
                        },
                        onCenterDoubleTap = viewModel::togglePlayPause,
                        onHorizontalScrubCommit = viewModel::seekTo,
                        onVolumeBoostPercentChanged = viewModel::setVolumeBoostPercent,
                        onBoostSpeedChanged = viewModel::setTemporarySpeedBoost,
                    )
                }

                if (state.isResolving || state.isBuffering || state.isRecoveringStream || state.isReconnecting) {
                    PlayerLoadingStatusOverlay(
                        isReconnecting = state.isReconnecting,
                        loadingStatusText = state.loadingStatusText,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                if (seekFeedbackText != null && !isInPipMode && !state.isPlayingTrailer) {
                    Surface(
                        color = Color(0xBB090B10),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text(
                            text = seekFeedbackText.orEmpty(),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        )
                    }
                }

                if (state.error != null) {
                    OttStreamUnavailableCard(
                        onRetry = { viewModel.resolveAndPrepare(forceRefresh = true) },
                        onBack = { onModeChanged(WatchPresentationMode.PORTRAIT) },
                        isOffline = state.isOfflineError,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                AnimatedVisibility(
                    visible = isScreenLocked && unlockButtonVisible && !isInPipMode && state.error == null && !state.isPlayingTrailer,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .padding(bottom = 28.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            isScreenLocked = false
                            unlockButtonVisible = false
                            controlsVisible = true
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("player_unlock_screen_button"),
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.player_unlock_screen), color = Color.White)
                    }
                }

                AnimatedVisibility(
                    visible = controlsVisible && !isScreenLocked && !isInPipMode && state.error == null && !state.isResolving && !state.isPlayingTrailer,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        PlayerControlsOverlay(
                            state = state,
                            canUsePip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O,
                            onBack = { onModeChanged(WatchPresentationMode.PORTRAIT) },
                            onTogglePlayPause = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.togglePlayPause()
                            },
                            onRewind = {
                                viewModel.seekBy(-10_000L)
                                seekFeedbackText = "-10s"
                            },
                            onForward = {
                                viewModel.seekBy(10_000L)
                                seekFeedbackText = "+10s"
                            },
                            onSeekTo = viewModel::seekTo,
                            onSkipIntro = {
                                if (!viewModel.skipIntro()) {
                                    seekFeedbackText = "+85s"
                                }
                            },
                            onSkipSegment = viewModel::skipSegment,
                            onNextEpisode = viewModel::playNextEpisode,
                            onOpenSwitchServer = {},
                            onOpenEpisodesDrawer = { showFullscreenSideDrawer = true },
                            onOpenQuality = {
                                settingsInitialPage = PlayerSettingsPage.QUALITY
                                showMoreOptionsSheet = true
                            },
                            onOpenSpeed = {
                                settingsInitialPage = PlayerSettingsPage.SPEED
                                showMoreOptionsSheet = true
                            },
                            onOpenAudioSubtitles = {
                                viewModel.searchOnlineSubtitles(state.baseTitle.ifBlank { state.title })
                                settingsInitialPage = PlayerSettingsPage.AUDIO_SUBTITLES
                                showMoreOptionsSheet = true
                            },
                            onCycleAspectRatio = viewModel::cycleAspectRatio,
                            onLockScreen = {
                                isScreenLocked = true
                                controlsVisible = false
                                unlockButtonVisible = true
                            },
                            onEnterPip = triggerPip,
                            onToggleFullscreen = { onModeChanged(WatchPresentationMode.PORTRAIT) },
                            onOpenCast = {
                                if (!CastAndExternalPlayerBridge.openCastSettings(context)) {
                                    viewModel.showTransientMessage("Cast settings unavailable")
                                }
                            },
                            onOpenSettings = {
                                settingsInitialPage = PlayerSettingsPage.MAIN
                                showMoreOptionsSheet = true
                            },
                        )

                        if (state.watchParty.isActive) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .safeDrawingPadding()
                                    .padding(top = 60.dp, end = 14.dp)
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .clickable { showFullscreenPartyChat = !showFullscreenPartyChat }
                                    .testTag("fullscreen_watch_party_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(OmniIcons.Chat, contentDescription = stringResource(R.string.watch_party_title), tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }

                // Floating timestamp-gated Skip Pill visible in bottom-right even while main controls are auto-hidden
                val ambientSkipPill = resolveActiveFloatingSkipPill(state)
                AnimatedVisibility(
                    visible = ambientSkipPill != null &&
                        !controlsVisible &&
                        !isScreenLocked &&
                        !isInPipMode &&
                        !showNextEpCountdown &&
                        state.error == null &&
                        !state.isResolving &&
                        !state.isPlayingTrailer,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .safeDrawingPadding()
                        .padding(end = 20.dp, bottom = 24.dp),
                ) {
                    ambientSkipPill?.let { action ->
                        FloatingSmartSkipPill(
                            action = action,
                            onSkipSegment = viewModel::skipSegment,
                            onSkipIntroFallback = {
                                if (!viewModel.skipIntro()) seekFeedbackText = "+85s"
                            },
                            onNextEpisode = viewModel::playNextEpisode,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = state.autoSkipUndoToast != null && !isInPipMode,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .safeDrawingPadding()
                        .padding(start = 20.dp, bottom = 76.dp),
                ) {
                    state.autoSkipUndoToast?.let { toast ->
                        OttAutoSkipUndoToast(
                            segmentLabel = toast.segmentLabel,
                            onUndo = viewModel::undoLastAutoSkip,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = state.showPostWatchReactionPrompt && !isInPipMode && state.error == null && !state.isPlayingTrailer,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .padding(horizontal = 20.dp, vertical = 80.dp),
                ) {
                    PostWatchReactionPrompt(
                        title = state.baseTitle.ifBlank { state.title },
                        selectedReaction = state.selectedReaction,
                        onSelectReaction = viewModel::togglePlayerReaction,
                        onDismiss = viewModel::dismissPostWatchReactionPrompt,
                        modifier = Modifier.widthIn(max = 460.dp),
                    )
                }

                AnimatedVisibility(
                    visible = showNextEpCountdown,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .safeDrawingPadding()
                        .padding(end = 20.dp, bottom = 76.dp),
                ) {
                    OttNextEpisodeCountdownCard(
                        nextEpisodeTitle = state.nextEpisodeLabel ?: stringResource(R.string.player_next_episode),
                        onPlayNow = {
                            dismissedNextEpKey = currentEpisodeKey
                            viewModel.playNextEpisode()
                        },
                        onCancel = { dismissedNextEpKey = currentEpisodeKey },
                    )
                }

                AnimatedVisibility(
                    visible = showFullscreenSideDrawer && !isInPipMode,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    FullscreenRightSideDrawer(
                        state = state,
                        onSelectSeason = viewModel::selectDrawerSeason,
                        onSelectSeriesEpisode = {
                            viewModel.jumpToEpisode(it)
                            showFullscreenSideDrawer = false
                        },
                        onSelectAnimeEpisode = {
                            viewModel.jumpToAnimeEpisode(it)
                            showFullscreenSideDrawer = false
                        },
                        onSelectUpNextItem = {
                            showFullscreenSideDrawer = false
                            onSelectUpNextItem(it)
                        },
                        onSwitchServer = { id, name ->
                            viewModel.switchServer(targetProviderId = id, displayName = name)
                            showFullscreenSideDrawer = false
                        },
                        onClose = { showFullscreenSideDrawer = false },
                    )
                }

                AnimatedVisibility(
                    visible = showFullscreenPartyChat && state.watchParty.isActive && !isInPipMode,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    WatchPartySideChatDrawer(
                        partyState = state.watchParty,
                        onSendChat = viewModel::sendWatchPartyChat,
                        onSendEmoji = viewModel::sendWatchPartyEmoji,
                        onClose = { showFullscreenPartyChat = false },
                    )
                }

                if (!state.snackbarMessage.isNullOrBlank() && !isInPipMode) {
                    Surface(
                        color = Color(0xE6141824),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .safeDrawingPadding()
                            .padding(top = 18.dp),
                    ) {
                        Text(
                            text = state.snackbarMessage.orEmpty(),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }

                if (showMoreOptionsSheet && effectiveMode == WatchPresentationMode.FULLSCREEN && !isInPipMode) {
                    PlayerSettingsMenu(
                        state = state,
                        isLandscapeDrawer = true,
                        initialPage = settingsInitialPage,
                        audioChoices = settingsAudioChoices,
                        onSelectAutoQuality = viewModel::selectAutoQuality,
                        onSelectFallbackQuality = viewModel::selectVideoQuality,
                        onSelectEmbeddedVideoTrack = viewModel::selectEmbeddedVideoQuality,
                        onSelectProviderQuality = viewModel::selectProviderQuality,
                        onSelectAudio = { choice ->
                            when (choice) {
                                is OttAudioChoice.ProviderVariant -> viewModel.selectAudioVariant(choice.variant)
                                is OttAudioChoice.Embedded -> viewModel.selectEmbeddedAudioTrack(choice.option)
                                is OttAudioChoice.AnimeMode -> viewModel.switchAnimeAudioTrack(choice.track)
                            }
                        },
                        onDisableSubtitles = viewModel::disableSubtitles,
                        onSelectEmbeddedSubtitle = viewModel::selectEmbeddedSubtitle,
                        onOpenFullSubtitleStyleAndSync = {
                            viewModel.searchOnlineSubtitles(state.baseTitle.ifBlank { state.title })
                            showAudioSubtitleSheet = true
                        },
                        onSelectSpeed = viewModel::setPlaybackSpeed,
                        onSelectAspectRatio = viewModel::selectAspectRatio,
                        onSelectServer = { id, name ->
                            viewModel.switchServer(targetProviderId = id, displayName = name)
                        },
                        onSetDspEnabled = viewModel::setAudioDspEnabled,
                        onSelectDspPreset = viewModel::selectAudioDspPreset,
                        onSetDspBand = viewModel::setAudioDspBandLevel,
                        onSetBassBoost = viewModel::setBassBoostStrength,
                        onSetVolumeBoost = viewModel::setVolumeBoostPercent,
                        onUpdateCalibration = viewModel::updateVideoCalibration,
                        onResetCalibration = viewModel::resetVideoCalibration,
                        onToggleAbRepeat = viewModel::toggleAbRepeatStep,
                        onClearAbRepeat = viewModel::clearAbRepeat,
                        onSelectSleepTimer = viewModel::selectSleepTimer,
                        onToggleAudioOnly = viewModel::toggleAudioOnlyBackground,
                        onCaptureScreenshot = captureScreenshot,
                        onLaunchExternalPlayer = {
                            val url = viewModel.getActivePlayableUrl()
                            if (url.isNullOrBlank()) {
                                viewModel.showTransientMessage("No active video stream")
                            } else {
                                val launched = CastAndExternalPlayerBridge.launchExternalPlayer(
                                    context = context,
                                    streamUrl = url,
                                    title = state.title,
                                    positionMs = state.currentPositionMs,
                                    chooserTitle = context.getString(R.string.player_external_handoff),
                                )
                                if (!launched) viewModel.showTransientMessage("No external video player found")
                            }
                        },
                        onOpenCastSettings = {
                            if (!CastAndExternalPlayerBridge.openCastSettings(context)) {
                                viewModel.showTransientMessage("Cast settings unavailable")
                            }
                        },
                        onToggleLanCastBridge = {
                            if (state.lanCastUrl != null) {
                                viewModel.stopLanCastBridge()
                            } else {
                                viewModel.startLanCastBridge()
                            }
                        },
                        onOpenWatchParty = {
                            if (state.watchParty.isActive) {
                                showFullscreenPartyChat = true
                            } else {
                                showWatchPartySheet = true
                            }
                        },
                        onDismiss = {
                            showMoreOptionsSheet = false
                            settingsInitialPage = PlayerSettingsPage.MAIN
                        },
                    )
                }
            }
        }
    }

    if (showMoreOptionsSheet && effectiveMode != WatchPresentationMode.FULLSCREEN) {
        PlayerSettingsMenu(
            state = state,
            isLandscapeDrawer = false,
            initialPage = settingsInitialPage,
            audioChoices = settingsAudioChoices,
            onSelectAutoQuality = viewModel::selectAutoQuality,
            onSelectFallbackQuality = viewModel::selectVideoQuality,
            onSelectEmbeddedVideoTrack = viewModel::selectEmbeddedVideoQuality,
            onSelectProviderQuality = viewModel::selectProviderQuality,
            onSelectAudio = { choice ->
                when (choice) {
                    is OttAudioChoice.ProviderVariant -> viewModel.selectAudioVariant(choice.variant)
                    is OttAudioChoice.Embedded -> viewModel.selectEmbeddedAudioTrack(choice.option)
                    is OttAudioChoice.AnimeMode -> viewModel.switchAnimeAudioTrack(choice.track)
                }
            },
            onDisableSubtitles = viewModel::disableSubtitles,
            onSelectEmbeddedSubtitle = viewModel::selectEmbeddedSubtitle,
            onOpenFullSubtitleStyleAndSync = {
                viewModel.searchOnlineSubtitles(state.baseTitle.ifBlank { state.title })
                showAudioSubtitleSheet = true
            },
            onSelectSpeed = viewModel::setPlaybackSpeed,
            onSelectAspectRatio = viewModel::selectAspectRatio,
            onSelectServer = { id, name ->
                viewModel.switchServer(targetProviderId = id, displayName = name)
            },
            onSetDspEnabled = viewModel::setAudioDspEnabled,
            onSelectDspPreset = viewModel::selectAudioDspPreset,
            onSetDspBand = viewModel::setAudioDspBandLevel,
            onSetBassBoost = viewModel::setBassBoostStrength,
            onSetVolumeBoost = viewModel::setVolumeBoostPercent,
            onUpdateCalibration = viewModel::updateVideoCalibration,
            onResetCalibration = viewModel::resetVideoCalibration,
            onToggleAbRepeat = viewModel::toggleAbRepeatStep,
            onClearAbRepeat = viewModel::clearAbRepeat,
            onSelectSleepTimer = viewModel::selectSleepTimer,
            onToggleAudioOnly = viewModel::toggleAudioOnlyBackground,
            onCaptureScreenshot = captureScreenshot,
            onLaunchExternalPlayer = {
                val url = viewModel.getActivePlayableUrl()
                if (url.isNullOrBlank()) {
                    viewModel.showTransientMessage("No active video stream")
                } else {
                    val launched = CastAndExternalPlayerBridge.launchExternalPlayer(
                        context = context,
                        streamUrl = url,
                        title = state.title,
                        positionMs = state.currentPositionMs,
                        chooserTitle = context.getString(R.string.player_external_handoff),
                    )
                    if (!launched) viewModel.showTransientMessage("No external video player found")
                }
            },
            onOpenCastSettings = {
                if (!CastAndExternalPlayerBridge.openCastSettings(context)) {
                    viewModel.showTransientMessage("Cast settings unavailable")
                }
            },
            onToggleLanCastBridge = {
                if (state.lanCastUrl != null) {
                    viewModel.stopLanCastBridge()
                } else {
                    viewModel.startLanCastBridge()
                }
            },
            onOpenWatchParty = { showWatchPartySheet = true },
            onDismiss = {
                showMoreOptionsSheet = false
                settingsInitialPage = PlayerSettingsPage.MAIN
            },
        )
    }

    if (showAudioSubtitleSheet) {
        UpgradedAudioSubtitlesSheet(
            state = state,
            audioChoices = settingsAudioChoices,
            onSelectAudio = { choice ->
                when (choice) {
                    is OttAudioChoice.ProviderVariant -> viewModel.selectAudioVariant(choice.variant)
                    is OttAudioChoice.Embedded -> viewModel.selectEmbeddedAudioTrack(choice.option)
                    is OttAudioChoice.AnimeMode -> viewModel.switchAnimeAudioTrack(choice.track)
                }
            },
            onDisableSubtitles = viewModel::disableSubtitles,
            onSelectEmbeddedSubtitle = viewModel::selectEmbeddedSubtitle,
            onSearchOnlineSubtitles = { q -> viewModel.searchOnlineSubtitles(q) },
            onBindOnlineSubtitle = { track, isSecondary ->
                viewModel.bindOnlineSubtitleZeroRestart(track, isSecondary = isSecondary)
            },
            onClearSecondarySubtitle = viewModel::clearSecondarySubtitle,
            onPickLocalSubtitle = { subtitlePickerLauncher.launch(arrayOf("*/*")) },
            onAdjustSubtitleOffset = viewModel::adjustSubtitleOffset,
            onResetSubtitleOffset = viewModel::resetSubtitleOffset,
            onAdjustAudioSyncOffset = viewModel::adjustAudioSyncOffset,
            onResetAudioSyncOffset = viewModel::resetAudioSyncOffset,
            onSelectSubtitleSize = viewModel::updateSubtitleSize,
            onSelectSubtitleColor = viewModel::updateSubtitleColor,
            onSelectSubtitleBgOpacity = viewModel::updateSubtitleBgOpacity,
            onDismiss = { showAudioSubtitleSheet = false },
        )
    }

    if (showWatchPartySheet) {
        WatchPartyModalSheet(
            partyState = state.watchParty,
            initialJoinCode = pendingJoinCodeInput,
            onHostRoom = viewModel::hostWatchParty,
            onJoinRoom = { code, endpoint -> viewModel.joinWatchParty(code, endpoint) },
            onSendChat = viewModel::sendWatchPartyChat,
            onSendEmoji = viewModel::sendWatchPartyEmoji,
            onLeaveRoom = viewModel::leaveWatchParty,
            onNotify = viewModel::showTransientMessage,
            onDismiss = { showWatchPartySheet = false },
        )
    }

    if (showQualityDialog) {
        OttQualityDialog(
            selectedQuality = state.selectedQuality,
            selectedQualityLabel = state.selectedQualityLabel,
            embeddedVideoTracks = state.embeddedVideoTracks,
            providerQualities = state.providerQualities,
            activeProviderQualityUrl = state.activeProviderQualityUrl,
            onSelectAuto = viewModel::selectAutoQuality,
            onSelectEmbeddedTrack = viewModel::selectEmbeddedVideoQuality,
            onSelectFallbackTier = viewModel::selectVideoQuality,
            onSelectProviderQuality = viewModel::selectProviderQuality,
            onDismiss = { showQualityDialog = false },
        )
    }

    if (showSpeedDialog) {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        AlertDialog(
            onDismissRequest = { showSpeedDialog = false },
            title = { Text(stringResource(R.string.player_speed_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    speeds.forEach { speed ->
                        val selected = state.playbackSpeed == speed
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    viewModel.setPlaybackSpeed(speed)
                                    showSpeedDialog = false
                                }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${speed}x",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            if (selected) {
                                Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSpeedDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    DownloadPickerBottomSheet(
        sheetState = state.downloadSheetState,
        onDismiss = viewModel::dismissDownloadSheet,
        onConfirmDownload = viewModel::confirmDownload,
    )
}

/**
 * Convenience overload for standalone NavHost routes; delegates directly to the single PlayerScreen.
 */
@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel,
    isInPipMode: Boolean,
    onPlayerPlayingStateChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var mode by remember { mutableStateOf(WatchPresentationMode.PORTRAIT) }
    PlayerScreen(
        viewModel = viewModel,
        presentationMode = mode,
        isInPipMode = isInPipMode,
        onPlayerPlayingStateChanged = onPlayerPlayingStateChanged,
        onModeChanged = { next ->
            if (next == WatchPresentationMode.MINI_PLAYER) {
                onBack()
            } else {
                mode = next
            }
        },
        onCloseSession = onBack,
    )
}

@Composable
internal fun PlayerLoadingStatusOverlay(
    isReconnecting: Boolean,
    loadingStatusText: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.primary,
        )
        val statusText = when {
            isReconnecting -> stringResource(R.string.player_reconnecting_pill)
            !loadingStatusText.isNullOrBlank() -> loadingStatusText
            else -> null
        }
        if (statusText != null) {
            Surface(
                color = Color(0xD90E1120),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                modifier = Modifier.testTag("player_status_pill"),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

private fun queryFileName(context: Context, uri: android.net.Uri): String? {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    } catch (_: Exception) {
        uri.lastPathSegment
    }
}
