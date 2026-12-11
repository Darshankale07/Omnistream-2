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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.core.DurationUtils
import com.example.ui.theme.OmniIcons
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel,
    isInPipMode: Boolean,
    onPlayerPlayingStateChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val exoPlayer by viewModel.playerFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current

    var controlsVisible by remember { mutableStateOf(true) }
    var isScreenLocked by remember { mutableStateOf(false) }
    var unlockButtonVisible by remember { mutableStateOf(false) }
    var seekFeedbackText by remember { mutableStateOf<String?>(null) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var showAudioSubtitleDialog by remember { mutableStateOf(false) }
    var showSwitchServerDialog by remember { mutableStateOf(false) }
    var awaitingServerSwitch by remember { mutableStateOf(false) }
    var showEpisodesDrawer by remember { mutableStateOf(false) }
    var isLandscapeLocked by remember { mutableStateOf(false) }
    var dismissedNextEpKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state.isPlaying) { onPlayerPlayingStateChanged(state.isPlaying) }
    DisposableEffect(Unit) { onDispose { onPlayerPlayingStateChanged(false) } }

    DisposableEffect(lifecycleOwner, isInPipMode) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.onHostStop(
                    isInPipMode = isInPipMode,
                    isChangingConfigurations = activity?.isChangingConfigurations == true,
                )
                Lifecycle.Event.ON_DESTROY -> viewModel.onHostDestroy(
                    isChangingConfigurations = activity?.isChangingConfigurations == true,
                )
                Lifecycle.Event.ON_START -> viewModel.onHostStart()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(activity) {
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (window != null) {
                WindowCompat.getInsetsController(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(controlsVisible, state.isPlaying, isScreenLocked) {
        if (controlsVisible && state.isPlaying && !isScreenLocked) {
            delay(3_500L)
            controlsVisible = false
        }
    }

    LaunchedEffect(unlockButtonVisible, isScreenLocked) {
        if (unlockButtonVisible && isScreenLocked) {
            delay(3_000L)
            unlockButtonVisible = false
        }
    }

    LaunchedEffect(seekFeedbackText) {
        if (seekFeedbackText != null) {
            delay(750L)
            seekFeedbackText = null
        }
    }

    LaunchedEffect(awaitingServerSwitch, state.isResolving, state.connectingServerName, state.error) {
        if (awaitingServerSwitch && !state.isResolving && state.connectingServerName == null) {
            awaitingServerSwitch = false
            if (state.error == null) {
                showSwitchServerDialog = false
            }
        }
    }

    val subtitlePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = queryFileName(context, uri) ?: "External Subtitles"
            viewModel.attachLocalSubtitle(uri, name)
        }
    }

    fun triggerPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            activity.enterPictureInPictureMode(params)
        }
    }

    fun toggleFullscreenOrientation() {
        if (activity == null) return
        isLandscapeLocked = !isLandscapeLocked
        activity.requestedOrientation = if (isLandscapeLocked) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    val currentEpisodeKey = "${state.seasonNumber}_${state.episodeNumber}"
    val remainingMs = (state.durationMs - state.currentPositionMs).coerceAtLeast(0L)
    val showNextEpCountdown = !state.isLive &&
        !isInPipMode &&
        state.error == null &&
        state.hasNextEpisode &&
        state.durationMs > 20_000L &&
        remainingMs in 1_000L..15_000L &&
        dismissedNextEpKey != currentEpisodeKey

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("player_root"),
    ) {
        // In-App Official Trailer / HTML Embed OR ExoPlayer Video Surface
        if ((state.isPlayingTrailer && state.fallbackTrailerYoutubeId != null) || state.isPlayingEmbed) {
            OttOfficialTrailerPlayer(
                youtubeVideoId = state.fallbackTrailerYoutubeId.orEmpty(),
                title = state.title,
                onBack = onBack,
                onOpenSwitchServer = {
                    viewModel.refreshServerStatuses()
                    showSwitchServerDialog = true
                },
                embedUrlOverride = state.embedWebUrl,
                isTrailerMode = state.isPlayingTrailer,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (exoPlayer != null && state.error == null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        resizeMode = state.aspectRatioMode.resizeMode
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        player = exoPlayer
                        SubtitleStyleApplier.applyToPlayerView(this, state.subtitleStyle)
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) view.player = exoPlayer
                    if (view.resizeMode != state.aspectRatioMode.resizeMode) {
                        view.resizeMode = state.aspectRatioMode.resizeMode
                    }
                    SubtitleStyleApplier.applyToPlayerView(view, state.subtitleStyle)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // JioHotstar-grade Gesture Layer (brightness, volume, double-tap seek, long-press 2x speed)
        if (state.error == null && !state.isPlayingTrailer) {
            OttPlayerGestureLayer(
                activity = activity,
                isLocked = isScreenLocked,
                isLive = state.isLive,
                isInPipMode = isInPipMode,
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
                onBoostSpeedChanged = viewModel::setTemporarySpeedBoost,
            )
        }

        // Resolving / Buffering / Recovering Spinner
        if (state.isResolving || state.isBuffering || state.isRecoveringStream) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                if (!state.connectingServerName.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.player_connecting_to_server, state.connectingServerName!!),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier.testTag("player_connecting_status_text"),
                    )
                } else if (state.isRecoveringStream) {
                    Text(
                        text = stringResource(R.string.player_recovering_stream),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                } else if (state.isResolving) {
                    Text(
                        text = stringResource(R.string.player_verifying),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                }
            }
        }

        // Double-tap seek feedback indicator
        AnimatedVisibility(
            visible = seekFeedbackText != null && !isInPipMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Surface(
                color = Color(0xBB090B10),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    text = seekFeedbackText.orEmpty(),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        }

        // Clean In-App Offline / Unavailable Card (Retry / Switch Server Bottom Sheet)
        if (state.error != null) {
            OttStreamUnavailableCard(
                onRetry = { viewModel.resolveAndPrepare(forceRefresh = true) },
                onSwitchServer = {
                    viewModel.refreshServerStatuses()
                    showSwitchServerDialog = true
                },
                onBack = onBack,
                showSwitchServer = state.supportsServerSwitch && !state.isOfflineError,
                isOffline = state.isOfflineError,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Screen Lock Floating Unlock Pill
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

        // Controls Overlay
        AnimatedVisibility(
            visible = controlsVisible && !isScreenLocked && !isInPipMode && state.error == null && !state.isResolving && !state.isPlayingTrailer,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            PlayerControlsOverlay(
                state = state,
                canUsePip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O,
                onBack = onBack,
                onTogglePlayPause = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.togglePlayPause()
                },
                onRewind = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.seekBy(-10_000L)
                    seekFeedbackText = "-10s"
                },
                onForward = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.seekBy(10_000L)
                    seekFeedbackText = "+10s"
                },
                onSeekTo = viewModel::seekTo,
                onSkipIntro = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.skipIntro()
                    seekFeedbackText = "+85s"
                },
                onNextEpisode = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.playNextEpisode()
                },
                onOpenSwitchServer = {
                    viewModel.refreshServerStatuses()
                    showSwitchServerDialog = true
                },
                onOpenEpisodesDrawer = { showEpisodesDrawer = true },
                onOpenQuality = { showQualityDialog = true },
                onOpenSpeed = { showSpeedDialog = true },
                onOpenAudioSubtitles = { showAudioSubtitleDialog = true },
                onCycleAspectRatio = viewModel::cycleAspectRatio,
                onLockScreen = {
                    isScreenLocked = true
                    controlsVisible = false
                    unlockButtonVisible = true
                },
                onEnterPip = ::triggerPip,
                onToggleFullscreen = ::toggleFullscreenOrientation,
            )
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

        // Auto "Next Episode in 10s" Overlay during final 15s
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
    }

    // Unified Video Quality Dialog (Auto + real HLS/DASH tracks + Provider direct stream variants)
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

    // Playback Speed Dialog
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

    // Unified Audio (SUB/DUB, Provider Variants, Embedded Multi-Audio) & Subtitles + Sync Dialog
    if (showAudioSubtitleDialog) {
        val audioChoices = remember(
            state.isAnime,
            state.animeAudioTrack,
            state.audioVariants,
            state.activeAudioVariantId,
            state.embeddedAudioTracks,
        ) {
            buildList<OttAudioChoice> {
                if (state.isAnime) {
                    add(
                        OttAudioChoice.AnimeMode(
                            track = AnimeAudioTrack.SUB,
                            label = "Japanese (SUB)",
                            selected = state.animeAudioTrack == AnimeAudioTrack.SUB,
                        ),
                    )
                    add(
                        OttAudioChoice.AnimeMode(
                            track = AnimeAudioTrack.DUB,
                            label = "English (DUB)",
                            selected = state.animeAudioTrack == AnimeAudioTrack.DUB,
                        ),
                    )
                }
                state.audioVariants.forEach { variant ->
                    add(
                        OttAudioChoice.ProviderVariant(
                            variant = variant,
                            selected = state.activeAudioVariantId == variant.id,
                        ),
                    )
                }
                state.embeddedAudioTracks.forEach { track ->
                    add(OttAudioChoice.Embedded(track))
                }
            }
        }
        OttAudioSubtitleDialog(
            audioChoices = audioChoices,
            embeddedSubtitles = state.embeddedSubtitles,
            selectedSubtitleLabel = state.selectedSubtitleLabel,
            subtitleStyle = state.subtitleStyle,
            subtitleOffsetMs = state.subtitleOffsetMs,
            isFetchingFallbackSubtitles = state.isFetchingFallbackSubtitles,
            onSelectAudio = { choice ->
                when (choice) {
                    is OttAudioChoice.ProviderVariant -> viewModel.selectAudioVariant(choice.variant)
                    is OttAudioChoice.Embedded -> viewModel.selectEmbeddedAudioTrack(choice.option)
                    is OttAudioChoice.AnimeMode -> viewModel.switchAnimeAudioTrack(choice.track)
                }
            },
            onDisableSubtitles = viewModel::disableSubtitles,
            onSelectSubtitle = viewModel::selectEmbeddedSubtitle,
            onPickLocalSubtitle = { subtitlePickerLauncher.launch(arrayOf("*/*")) },
            onAdjustSubtitleOffset = viewModel::adjustSubtitleOffset,
            onResetSubtitleOffset = viewModel::resetSubtitleOffset,
            onSelectSubtitleSize = viewModel::updateSubtitleSize,
            onSelectSubtitleColor = viewModel::updateSubtitleColor,
            onSelectSubtitleBgOpacity = viewModel::updateSubtitleBgOpacity,
            onDismiss = { showAudioSubtitleDialog = false },
        )
    }

    // Clean, Zero-Manual Switch Server ModalBottomSheet
    if (showSwitchServerDialog) {
        OttSwitchServerBottomSheet(
            activeProviderId = state.providerId,
            serverStatuses = state.serverStatuses,
            availableServers = state.availableServers,
            connectingServerName = state.connectingServerName,
            onSelectServer = { serverId, displayName ->
                awaitingServerSwitch = true
                viewModel.switchServer(targetProviderId = serverId, displayName = displayName)
            },
            onDismiss = {
                awaitingServerSwitch = false
                showSwitchServerDialog = false
            },
        )
    }

    // Unified In-Player Episodes Drawer (supports both TV Series and Anime)
    if (showEpisodesDrawer && state.hasEpisodesDrawer) {
        if (state.isAnime) {
            val animeItems = remember(state.animeEpisodes, state.episodeNumber) {
                state.animeEpisodes.map { ep ->
                    OttEpisodeDrawerItem(
                        id = ep.episodeId,
                        numberLabel = "Ep ${ep.number}",
                        title = ep.title,
                        isCurrent = ep.number == state.episodeNumber,
                    )
                }
            }
            OttEpisodesDrawerDialog(
                episodes = animeItems,
                onSelectEpisode = { clicked ->
                    val ep = state.animeEpisodes.firstOrNull { it.episodeId == clicked.id }
                    if (ep != null) viewModel.jumpToAnimeEpisode(ep)
                },
                onDismiss = { showEpisodesDrawer = false },
            )
        } else {
            val drawerItems = remember(state.seasonEpisodes, state.seasonNumber, state.episodeNumber) {
                state.seasonEpisodes.map { ep ->
                    OttEpisodeDrawerItem(
                        id = "s${ep.seasonNumber}_e${ep.episodeNumber}",
                        numberLabel = "E${ep.episodeNumber}",
                        title = ep.title,
                        isCurrent = ep.seasonNumber == state.seasonNumber && ep.episodeNumber == state.episodeNumber,
                    )
                }
            }
            OttEpisodesDrawerDialog(
                seasons = state.availableSeasons,
                selectedSeason = state.seasonNumber,
                episodes = drawerItems,
                onSelectSeason = viewModel::selectDrawerSeason,
                onSelectEpisode = { clicked ->
                    val ep = state.seasonEpisodes.firstOrNull {
                        "s${it.seasonNumber}_e${it.episodeNumber}" == clicked.id
                    }
                    if (ep != null) viewModel.jumpToEpisode(ep)
                },
                onDismiss = { showEpisodesDrawer = false },
            )
        }
    }
}

@Composable
internal fun PlayerControlsOverlay(
    state: PlayerUiState,
    canUsePip: Boolean,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRewind: () -> Unit,
    onForward: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipIntro: () -> Unit,
    onNextEpisode: () -> Unit,
    onOpenSwitchServer: () -> Unit,
    onOpenEpisodesDrawer: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenAudioSubtitles: () -> Unit,
    onCycleAspectRatio: () -> Unit,
    onLockScreen: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleFullscreen: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xB3000000),
                        Color(0x22000000),
                        Color(0xCC000000),
                    ),
                ),
            )
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Top bar: Back, Title + S1 E3, Switch Server, Episodes Drawer, Lock, PiP
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("player_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.details_back_cd),
                    tint = Color.White,
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (state.supportsServerSwitch) {
                Surface(
                    onClick = onOpenSwitchServer,
                    color = Color(0x99141A26),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .testTag("player_switch_server_button"),
                ) {
                    Text(
                        text = state.activeServerDisplayName ?: stringResource(R.string.player_switch_server),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            if (state.hasEpisodesDrawer) {
                TextButton(
                    onClick = onOpenEpisodesDrawer,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("player_episodes_drawer_button"),
                ) {
                    Text(
                        text = stringResource(R.string.player_episodes_drawer_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                }
            }
            if (state.isLive) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiary,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_live_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            IconButton(
                onClick = onLockScreen,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("player_lock_screen_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.player_lock_screen_cd),
                    tint = Color.White,
                )
            }
            if (canUsePip) {
                IconButton(
                    onClick = onEnterPip,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("player_pip_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.PictureInPicture,
                        contentDescription = stringResource(R.string.player_pip_cd),
                        tint = Color.White,
                    )
                }
            }
        }

        // Center playback buttons
        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            if (!state.isLive) {
                IconButton(
                    onClick = onRewind,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("player_rewind_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.Replay10,
                        contentDescription = stringResource(R.string.player_rewind_cd),
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = CircleShape,
                modifier = Modifier.size(64.dp),
            ) {
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("player_play_pause_button"),
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) OmniIcons.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (state.isPlaying) R.string.player_pause_cd else R.string.player_play_cd,
                        ),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }

            if (!state.isLive) {
                IconButton(
                    onClick = onForward,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("player_forward_button"),
                ) {
                    Icon(
                        imageVector = OmniIcons.Forward10,
                        contentDescription = stringResource(R.string.player_forward_cd),
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
        }

        // Bottom Controls: Skip Intro + Buffered ScrubBar + Quality + Speed + Audio/Subtitles + Aspect Ratio + Fullscreen
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!state.isLive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onSkipIntro,
                        modifier = Modifier
                            .height(40.dp)
                            .testTag("player_skip_intro_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.player_skip_intro),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                    if (state.hasNextEpisode) {
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onNextEpisode,
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("player_next_episode_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.player_next_episode),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            if (!state.isLive && state.durationMs > 0L) {
                OttScrubBar(
                    positionMs = state.currentPositionMs,
                    bufferedPositionMs = state.bufferedPositionMs,
                    durationMs = state.durationMs,
                    onSeekTo = onSeekTo,
                    skipSegments = state.skipSegments,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (!state.isLive) {
                    Text(
                        text = "${DurationUtils.formatDurationMs(state.currentPositionMs)} / ${
                            DurationUtils.formatDurationMs(state.durationMs)
                        }",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                } else {
                    Text(
                        text = "Live Stream",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!state.isLive) {
                        TextButton(
                            onClick = onOpenQuality,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("player_quality_button"),
                        ) {
                            Text(
                                text = state.selectedQualityLabel,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        TextButton(
                            onClick = onOpenSpeed,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("player_speed_button"),
                        ) {
                            Text(
                                text = "${state.playbackSpeed}x",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }

                    TextButton(
                        onClick = onCycleAspectRatio,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("player_aspect_ratio_button"),
                    ) {
                        Text(
                            text = state.aspectRatioMode.label,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }

                    IconButton(
                        onClick = onOpenAudioSubtitles,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("player_subtitles_button"),
                    ) {
                        Icon(
                            imageVector = OmniIcons.Subtitles,
                            contentDescription = stringResource(R.string.player_audio_subtitles_title),
                            tint = if (state.selectedSubtitleLabel != null || state.activeAudioVariantId != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.White
                            },
                        )
                    }

                    IconButton(
                        onClick = onToggleFullscreen,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("player_fullscreen_button"),
                    ) {
                        Icon(
                            imageVector = OmniIcons.Fullscreen,
                            contentDescription = stringResource(R.string.player_fullscreen_cd),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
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
