package com.example.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.domain.model.PlaybackRequest

/**
 * Presentation mode for the unified dual-mode Watch Screen.
 * All three modes share a single `movableContentOf` ExoPlayer surface so switching between
 * Portrait, Landscape Fullscreen, and Floating Mini-Player never restarts or interrupts playback.
 */
enum class WatchPresentationMode {
    PORTRAIT,
    FULLSCREEN,
    MINI_PLAYER,
}

@Stable
class ActiveWatchSessionController {
    var activeRequest by mutableStateOf<PlaybackRequest?>(null)
        private set

    var sessionNonce by mutableLongStateOf(0L)
        private set

    var presentationMode by mutableStateOf(WatchPresentationMode.PORTRAIT)
        private set

    val isActive: Boolean
        get() = activeRequest != null

    val sessionKey: String
        get() {
            val req = activeRequest ?: return "none"
            return "${req.source.name}_${req.exactId}_${req.seasonNumber ?: 0}_${req.episodeNumber ?: 0}_${req.animeEpisodeId.orEmpty()}_$sessionNonce"
        }

    fun launch(
        request: PlaybackRequest,
        initialMode: WatchPresentationMode = WatchPresentationMode.PORTRAIT,
    ) {
        val sameRequest = activeRequest == request
        activeRequest = request
        if (!sameRequest) {
            sessionNonce++
        }
        presentationMode = initialMode
    }

    fun setMode(mode: WatchPresentationMode) {
        if (activeRequest != null) {
            presentationMode = mode
        }
    }

    fun minimize() {
        if (activeRequest != null) {
            presentationMode = WatchPresentationMode.MINI_PLAYER
        }
    }

    fun expandToPortrait() {
        if (activeRequest != null) {
            presentationMode = WatchPresentationMode.PORTRAIT
        }
    }

    fun enterFullscreen() {
        if (activeRequest != null) {
            presentationMode = WatchPresentationMode.FULLSCREEN
        }
    }

    fun close() {
        activeRequest = null
        presentationMode = WatchPresentationMode.PORTRAIT
    }
}
