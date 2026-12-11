package com.example.ui.player

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.core.AppLogger

/**
 * In-process bridge linking the active ExoPlayer instance to [OmniAudioPlaybackService]
 * when the user enables Audio-Only Background Playback.
 */
object OmniAudioSessionBridge {
    @Volatile
    var activePlayer: Player? = null

    fun startAudioBackgroundService(context: Context) {
        val intent = Intent(context.applicationContext, OmniAudioPlaybackService::class.java)
        runCatching {
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }.onFailure {
            AppLogger.w("OmniAudioService", "Unable to start audio background service", it)
        }
    }

    fun stopAudioBackgroundService(context: Context) {
        val intent = Intent(context.applicationContext, OmniAudioPlaybackService::class.java)
        runCatching {
            context.applicationContext.stopService(intent)
        }.onFailure {
            AppLogger.w("OmniAudioService", "Unable to stop audio background service", it)
        }
    }
}

/**
 * Media3 [MediaSessionService] providing background audio playback with media controls
 * notification when Audio-Only Background Mode is toggled on inside the player.
 */
@OptIn(UnstableApi::class)
class OmniAudioPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = OmniAudioSessionBridge.activePlayer
        if (player != null) {
            mediaSession = runCatching {
                MediaSession.Builder(this, player)
                    .setId("omnistream_audio_session")
                    .build()
            }.onFailure {
                AppLogger.w("OmniAudioService", "Failed creating MediaSession", it)
            }.getOrNull()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (mediaSession == null) {
            val player = OmniAudioSessionBridge.activePlayer
            if (player != null) {
                mediaSession = runCatching {
                    MediaSession.Builder(this, player)
                        .setId("omnistream_audio_session")
                        .build()
                }.getOrNull()
            } else {
                stopSelf()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }
}
