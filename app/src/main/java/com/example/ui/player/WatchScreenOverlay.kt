package com.example.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.drawable.BitmapDrawable
import android.os.Build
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.R
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.domain.model.MediaItem
import com.example.ui.theme.OmniIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dual-mode Watch Screen + Floating Mini-Player overlay built around a SINGLE `movableContentOf`
 * ExoPlayer surface so switching between Portrait Watch Screen, Landscape Fullscreen, and
 * Floating Mini-Player never restarts or interrupts playback.
 */
@OptIn(UnstableApi::class)
@Composable
fun WatchScreenHost(
    viewModel: PlayerViewModel,
    presentationMode: WatchPresentationMode,
    isInPipMode: Boolean,
    pendingWatchPartyCode: String? = null,
    onConsumePendingWatchPartyCode: () -> Unit = {},
    onPlayerPlayingStateChanged: (Boolean) -> Unit,
    onModeChanged: (WatchPresentationMode) -> Unit,
    onSelectUpNextItem: (MediaItem) -> Unit,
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
    var showSwitchServerSheet by remember { mutableStateOf(false) }
    var showWatchPartySheet by remember { mutableStateOf(false) }
    var showFullscreenSideDrawer by remember { mutableStateOf(false) }
    var showFullscreenPartyChat by remember { mutableStateOf(false) }
    var pendingJoinCodeInput by remember { mutableStateOf("") }
    var dismissedNextEpKey by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    val ambientGlowColor = com.example.ui.theme.rememberAmbientWashColor(
        imageUrl = state.posterUrl,
        fallback = MaterialTheme.colorScheme.secondary,
    )

    // Handle deep link omnistream://party/{code}
    LaunchedEffect(pendingWatchPartyCode) {
        if (!pendingWatchPartyCode.isNullOrBlank()) {
            pendingJoinCodeInput = pendingWatchPartyCode
            showWatchPartySheet = true
            onConsumePendingWatchPartyCode()
        }
    }

    // Auto-clear transient snackbar toast
    LaunchedEffect(state.snackbarMessage) {
        if (state.snackbarMessage != null) {
            delay(2_600L)
            viewModel.clearSnackbarMessage()
        }
    }

    // Notify MainActivity whether active player is playing (for PiP eligibility)
    LaunchedEffect(state.isPlaying) {
        onPlayerPlayingStateChanged(state.isPlaying)
    }
    DisposableEffect(Unit) {
        onDispose { onPlayerPlayingStateChanged(false) }
    }

    // Keep screen on while actively playing in Portrait or Fullscreen
    DisposableEffect(activity, effectiveMode) {
        if (effectiveMode != WatchPresentationMode.MINI_PLAYER) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Fullscreen locks SCREEN_ORIENTATION_SENSOR_LANDSCAPE and hides system bars; Portrait/Mini restores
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

    // Lifecycle observer preserving Audio-Only Background and PiP playback
    DisposableEffect(lifecycleOwner, isInPipMode) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.onHostStop(
                    isInPipMode = isInPipMode,
                    isChangingConfigurations = activity?.isChangingConfigurations == true,
                )
                Lifecycle.Event.ON_START -> viewModel.onHostStart()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 3.5-second auto-hide HUD timer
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

    // Back press handling: Fullscreen -> Portrait -> Mini-Player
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
            val name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "Local Subtitle"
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

    // SINGLE movableContentOf ExoPlayer surface shared across Portrait, Fullscreen & Mini-Player!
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

                when {
                    state.isPlayingEmbed || (state.isPlayingTrailer && !state.fallbackTrailerYoutubeId.isNullOrBlank()) -> {
                        OttOfficialTrailerPlayer(
                            youtubeVideoId = state.fallbackTrailerYoutubeId.orEmpty(),
                            title = state.title,
                            onBack = { onModeChanged(WatchPresentationMode.MINI_PLAYER) },
                            onOpenSwitchServer = {
                                viewModel.refreshServerStatuses()
                                showSwitchServerSheet = true
                            },
                            embedUrlOverride = state.embedWebUrl,
                            isTrailerMode = state.isPlayingTrailer,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    exoPlayer != null -> {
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
                }

                // Eye-Care Night Warmth fallback overlay (ensures warm filter works cleanly on API < 31 too)
                if (state.videoCalibration.nightWarmth > 0.01f && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFFFF9800).copy(alpha = state.videoCalibration.nightWarmth * 0.24f)),
                    )
                }

                // Audio-Only Background Indicator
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

                // Zero-Restart Primary & Secondary Bilingual Dual-Subtitles Overlay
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

                // Floating Watch Party Emoji Bursts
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
                // Pinned 16:9 Top Player with Palette Ambient Glow
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .background(Color.Black),
                ) {
                    sharedVideoSurface(Modifier.fillMaxSize())

                    if (state.error == null && !state.isPlayingTrailer && !state.isPlayingEmbed) {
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

                    // Loading / Buffering
                    if (state.isResolving || state.isBuffering || state.isRecoveringStream) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }

                    // Error Card
                    if (state.error != null) {
                        OttStreamUnavailableCard(
                            onRetry = { viewModel.resolveAndPrepare(forceRefresh = true) },
                            onSwitchServer = {
                                viewModel.refreshServerStatuses()
                                showSwitchServerSheet = true
                            },
                            onBack = { onModeChanged(WatchPresentationMode.MINI_PLAYER) },
                            showSwitchServer = state.supportsServerSwitch && !state.isOfflineError,
                            isOffline = state.isOfflineError,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }

                    // Compact Portrait Player Controls HUD
                    androidx.compose.animation.AnimatedVisibility(
                        visible = controlsVisible && state.error == null && !state.isPlayingTrailer && !state.isPlayingEmbed,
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
                            onOpenSpeed = { showSpeedDialog = true },
                            onOpenMoreOptions = { showMoreOptionsSheet = true },
                            onEnterFullscreen = { onModeChanged(WatchPresentationMode.FULLSCREEN) },
                        )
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

                // Below-the-player Scrollable Watch Screen Metadata, Episodes & Up Next
                Box(modifier = Modifier.weight(1f)) {
                    PortraitWatchMetadataContent(
                        state = state,
                        ambientGlowColor = ambientGlowColor,
                        onToggleMyList = viewModel::toggleMyList,
                        onDownload = viewModel::enqueueCurrentDownload,
                        onOpenAudioSubtitles = {
                            viewModel.searchOnlineSubtitles(state.baseTitle.ifBlank { state.title })
                            showAudioSubtitleSheet = true
                        },
                        onOpenWatchParty = { showWatchPartySheet = true },
                        onOpenMoreOptions = { showMoreOptionsSheet = true },
                        onOpenSwitchServer = {
                            viewModel.refreshServerStatuses()
                            showSwitchServerSheet = true
                        },
                        onSelectSeason = viewModel::selectDrawerSeason,
                        onSelectSeriesEpisode = viewModel::jumpToEpisode,
                        onSelectAnimeEpisode = viewModel::jumpToAnimeEpisode,
                        onSelectUpNextItem = onSelectUpNextItem,
                    )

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

                if (state.error == null && !state.isPlayingTrailer && !state.isPlayingEmbed) {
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

                if (state.isResolving || state.isBuffering || state.isRecoveringStream) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                if (seekFeedbackText != null && !isInPipMode) {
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
                        onSwitchServer = {
                            viewModel.refreshServerStatuses()
                            showSwitchServerSheet = true
                        },
                        onBack = { onModeChanged(WatchPresentationMode.PORTRAIT) },
                        showSwitchServer = state.supportsServerSwitch && !state.isOfflineError,
                        isOffline = state.isOfflineError,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                // Screen Lock Floating Unlock Pill
                AnimatedVisibility(
                    visible = isScreenLocked && unlockButtonVisible && !isInPipMode && state.error == null,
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

                // Fullscreen OTT Controls Overlay
                AnimatedVisibility(
                    visible = controlsVisible && !isScreenLocked && !isInPipMode && state.error == null && !state.isResolving && !state.isPlayingTrailer && !state.isPlayingEmbed,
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
                                viewModel.skipIntro()
                                seekFeedbackText = "+85s"
                            },
                            onNextEpisode = viewModel::playNextEpisode,
                            onOpenSwitchServer = {
                                viewModel.refreshServerStatuses()
                                showSwitchServerSheet = true
                            },
                            onOpenEpisodesDrawer = { showFullscreenSideDrawer = true },
                            onOpenQuality = { showQualityDialog = true },
                            onOpenSpeed = { showSpeedDialog = true },
                            onOpenAudioSubtitles = {
                                viewModel.searchOnlineSubtitles(state.baseTitle.ifBlank { state.title })
                                showAudioSubtitleSheet = true
                            },
                            onCycleAspectRatio = { showMoreOptionsSheet = true },
                            onLockScreen = {
                                isScreenLocked = true
                                controlsVisible = false
                                unlockButtonVisible = true
                            },
                            onEnterPip = triggerPip,
                            onToggleFullscreen = { onModeChanged(WatchPresentationMode.PORTRAIT) },
                        )

                        // Quick Pro Tools & Watch Party Side Chat buttons on top-right
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .safeDrawingPadding()
                                .padding(top = 60.dp, end = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                color = Color(0xAA090B10),
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .clickable { showMoreOptionsSheet = true }
                                    .testTag("fullscreen_more_options_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.player_more_options_title), tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                            Surface(
                                color = if (state.watchParty.isActive) MaterialTheme.colorScheme.primary else Color(0xAA090B10),
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        if (state.watchParty.isActive) {
                                            showFullscreenPartyChat = !showFullscreenPartyChat
                                        } else {
                                            showWatchPartySheet = true
                                        }
                                    }
                                    .testTag("fullscreen_watch_party_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(OmniIcons.Chat, contentDescription = stringResource(R.string.watch_party_title), tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }

                // 3-Second AniSkip / IntroDB Auto-Skip Undo Toast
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

                // Bottom-Right "Next Episode in 10s" Countdown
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

                // Right-Side Episodes / Up Next / Switch Source Drawer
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

                // Collapsible Watch Party Side Chat Drawer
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
            }
        }
    }

    // --- Shared Modal Bottom Sheets & Dialogs ---

    if (showMoreOptionsSheet) {
        PlayerMoreOptionsSheet(
            state = state,
            onSelectAspectRatio = viewModel::selectAspectRatio,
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
            onNotify = viewModel::showTransientMessage,
            onDismiss = { showMoreOptionsSheet = false },
        )
    }

    if (showAudioSubtitleSheet) {
        val audioChoices = remember(
            state.isAnime,
            state.animeAudioTrack,
            state.audioVariants,
            state.activeAudioVariantId,
            state.embeddedAudioTracks,
        ) {
            buildList<OttAudioChoice> {
                if (state.isAnime) {
                    add(OttAudioChoice.AnimeMode(AnimeAudioTrack.SUB, "Japanese (SUB)", state.animeAudioTrack == AnimeAudioTrack.SUB))
                    add(OttAudioChoice.AnimeMode(AnimeAudioTrack.DUB, "English (DUB)", state.animeAudioTrack == AnimeAudioTrack.DUB))
                }
                state.audioVariants.forEach { variant ->
                    add(OttAudioChoice.ProviderVariant(variant, state.activeAudioVariantId == variant.id))
                }
                state.embeddedAudioTracks.forEach { track ->
                    add(OttAudioChoice.Embedded(track))
                }
            }
        }
        UpgradedAudioSubtitlesSheet(
            state = state,
            audioChoices = audioChoices,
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

    if (showSwitchServerSheet) {
        OttSwitchServerBottomSheet(
            activeProviderId = state.providerId,
            serverStatuses = state.serverStatuses,
            availableServers = state.availableServers,
            connectingServerName = state.connectingServerName,
            onSelectServer = { serverId, displayName ->
                viewModel.switchServer(targetProviderId = serverId, displayName = displayName)
                showSwitchServerSheet = false
            },
            onDismiss = { showSwitchServerSheet = false },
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
}

@Composable
private fun CompactPortraitPlayerHud(
    state: PlayerUiState,
    onMinimize: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRewind: () -> Unit,
    onForward: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenMoreOptions: () -> Unit,
    onEnterFullscreen: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xAA000000), Color.Transparent, Color(0xCC000000)),
                ),
            ),
    ) {
        // Top Row: Minimize chevron + Speed + Settings gear
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onMinimize,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("portrait_player_minimize_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.watch_minimize_cd),
                    tint = Color.White,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onOpenSpeed,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("portrait_player_speed_button"),
                ) {
                    Icon(OmniIcons.Speed, contentDescription = stringResource(R.string.player_speed_title), tint = Color.White)
                }
                IconButton(
                    onClick = onOpenMoreOptions,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("portrait_player_settings_button"),
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.player_more_options_title), tint = Color.White)
                }
            }
        }

        // Center Row: -10s / Play-Pause / +10s
        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!state.isLive) {
                IconButton(
                    onClick = onRewind,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("portrait_player_rewind_button"),
                ) {
                    Icon(OmniIcons.Replay10, contentDescription = "-10s", tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }
            IconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000))
                    .testTag("portrait_player_play_pause_button"),
            ) {
                Icon(
                    imageVector = if (state.isPlaying) OmniIcons.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (state.isPlaying) R.string.player_pause else R.string.player_play),
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
            if (!state.isLive) {
                IconButton(
                    onClick = onForward,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("portrait_player_forward_button"),
                ) {
                    Icon(OmniIcons.Forward10, contentDescription = "+10s", tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }
        }

        // Bottom Row: Scrubber + Fullscreen toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!state.isLive && state.durationMs > 0L) {
                OttScrubBar(
                    positionMs = state.currentPositionMs,
                    bufferedPositionMs = state.bufferedPositionMs,
                    durationMs = state.durationMs,
                    onSeekTo = onSeekTo,
                    skipSegments = state.skipSegments,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            IconButton(
                onClick = onEnterFullscreen,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("portrait_player_fullscreen_button"),
            ) {
                Icon(
                    imageVector = OmniIcons.Fullscreen,
                    contentDescription = stringResource(R.string.watch_fullscreen_cd),
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
private fun DualSubtitleOverlay(
    primaryText: String?,
    secondaryText: String?,
    style: SubtitleStylePreferences,
    modifier: Modifier = Modifier,
) {
    val bgColor = Color(style.backgroundOpacity.argbBackgroundColor)
    val textColor = Color(style.color.argbColor)
    val fontSizeSp = style.size.textSizeSp.sp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!secondaryText.isNullOrBlank()) {
            Surface(
                color = if (style.backgroundOpacity == SubtitleBgOpacityOption.TRANSPARENT) {
                    Color.Black.copy(alpha = 0.45f)
                } else {
                    bgColor
                },
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = secondaryText,
                    color = Color(0xFF9BE7FF),
                    fontSize = (fontSizeSp.value * 0.85f).sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        if (!primaryText.isNullOrBlank()) {
            Surface(
                color = bgColor,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = primaryText,
                    color = textColor,
                    fontSize = fontSizeSp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun FullscreenRightSideDrawer(
    state: PlayerUiState,
    onSelectSeason: (Int) -> Unit,
    onSelectSeriesEpisode: (com.example.domain.model.TvEpisode) -> Unit,
    onSelectAnimeEpisode: (com.example.anime.domain.model.AnimeEpisode) -> Unit,
    onSelectUpNextItem: (MediaItem) -> Unit,
    onSwitchServer: (String?, String) -> Unit,
    onClose: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(0) } // 0 = Episodes, 1 = Up Next, 2 = Sources

    Surface(
        color = Color(0xEB0C1018),
        shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier
            .width(320.dp)
            .fillMaxHeight()
            .testTag("fullscreen_right_drawer"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = activeTab == 0, onClick = { activeTab = 0 }, label = { Text("Episodes") })
                    FilterChip(selected = activeTab == 1, onClick = { activeTab = 1 }, label = { Text("Up Next") })
                    FilterChip(selected = activeTab == 2, onClick = { activeTab = 2 }, label = { Text("Source") })
                }
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White)
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (activeTab) {
                    0 -> {
                        if (state.isSeries) {
                            items(state.seasonEpisodes, key = { "fs_s${it.seasonNumber}_e${it.episodeNumber}" }) { ep ->
                                val current = ep.seasonNumber == state.seasonNumber && ep.episodeNumber == state.episodeNumber
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onSelectSeriesEpisode(ep) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("E${ep.episodeNumber}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    Text(ep.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else if (state.isAnime) {
                            items(state.animeEpisodes, key = { "fs_ep_${it.number}" }) { ep ->
                                val current = ep.number == state.episodeNumber
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onSelectAnimeEpisode(ep) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Ep ${ep.number}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    Text(ep.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    1 -> {
                        items(state.upNextItems, key = { "fs_up_${it.exactId}" }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .clickable { onSelectUpNextItem(item) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(item.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    2 -> {
                        items(state.serverStatuses, key = { "fs_srv_${it.id}" }) { srv ->
                            val isActive = srv.id == state.providerId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                                    .clickable { onSwitchServer(srv.id, srv.displayName) }
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(srv.displayName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isActive) {
                                    Icon(Icons.Filled.Check, contentDescription = "Active", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
