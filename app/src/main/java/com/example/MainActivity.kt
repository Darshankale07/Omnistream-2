package com.example

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.AppLogger
import com.example.ui.navigation.OmniStreamRoot
import com.example.ui.player.PipRemoteCommand
import com.example.ui.player.WatchPartyDeepLinkParser
import com.example.ui.theme.OmniStreamTheme

class MainActivity : ComponentActivity() {

    private var isInPipMode by mutableStateOf(false)
    private var isActivePlayerPlaying: Boolean = false
    private var pendingWatchPartyCode by mutableStateOf<String?>(null)
    private var pendingOpenDownloads by mutableStateOf(false)
    private var pipReceiverRegistered: Boolean = false

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val appContainer = (application as? OmniStreamApp)?.container ?: return
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> appContainer.pipActionController.dispatch(PipRemoteCommand.TOGGLE_PLAY_PAUSE)
                ACTION_PIP_FORWARD_10S -> appContainer.pipActionController.dispatch(PipRemoteCommand.FORWARD_10S)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        handleIncomingIntent(intent)
        registerPipActionReceiver()
        val container = (application as OmniStreamApp).container

        setContent {
            val amoledPureBlack by container.settingsStore.amoledPureBlack
                .collectAsStateWithLifecycle(initialValue = false)
            androidx.compose.runtime.SideEffect {
                val bgColor = if (amoledPureBlack) Color.BLACK else 0xFF07070F.toInt()
                window.decorView.setBackgroundColor(bgColor)
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                    navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                )
            }
            OmniStreamTheme(amoledPureBlack = amoledPureBlack) {
                OmniStreamRoot(
                    container = container,
                    isInPipMode = isInPipMode,
                    pendingWatchPartyCode = pendingWatchPartyCode,
                    onConsumePendingWatchPartyCode = { pendingWatchPartyCode = null },
                    pendingOpenDownloads = pendingOpenDownloads,
                    onConsumePendingOpenDownloads = { pendingOpenDownloads = false },
                    onPlayerPlayingStateChanged = { playing ->
                        isActivePlayerPlaying = playing
                        syncPictureInPictureParams()
                    },
                )
            }
        }
        syncPictureInPictureParams()
    }

    override fun onDestroy() {
        if (pipReceiverRegistered) {
            runCatching { unregisterReceiver(pipActionReceiver) }
            pipReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun registerPipActionReceiver() {
        if (pipReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_FORWARD_10S)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                pipActionReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            pipReceiverRegistered = true
        }
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        if (incoming.getBooleanExtra(com.example.data.download.OmniDownloadService.EXTRA_OPEN_DOWNLOADS, false)) {
            pendingOpenDownloads = true
        }
        if (incoming.action != Intent.ACTION_VIEW) return
        val roomCode = WatchPartyDeepLinkParser.parseRoomCode(incoming.data)
        if (roomCode != null) {
            pendingWatchPartyCode = roomCode
        }
    }

    private fun supportsPip(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun syncPictureInPictureParams() {
        if (!supportsPip() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            setPictureInPictureParams(
                buildPipParams(
                    isPlaying = isActivePlayerPlaying,
                    autoEnter = isActivePlayerPlaying,
                ),
            )
        }.onFailure { err ->
            AppLogger.w("MainActivity", "Unable to update Picture-in-Picture params", err)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPipParams(
        isPlaying: Boolean,
        autoEnter: Boolean,
    ): PictureInPictureParams {
        val playPauseIntent = PendingIntent.getBroadcast(
            this,
            REQUEST_CODE_PIP_PLAY_PAUSE,
            Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val playPauseLabel = getString(
            if (isPlaying) R.string.pip_action_pause else R.string.pip_action_play,
        )
        val playPauseIcon = Icon.createWithResource(
            this,
            if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
        )
        val playPauseAction = RemoteAction(
            playPauseIcon,
            playPauseLabel,
            playPauseLabel,
            playPauseIntent,
        )

        val forwardIntent = PendingIntent.getBroadcast(
            this,
            REQUEST_CODE_PIP_FORWARD_10S,
            Intent(ACTION_PIP_FORWARD_10S).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val forwardLabel = getString(R.string.pip_action_forward_10s)
        val forwardAction = RemoteAction(
            Icon.createWithResource(this, android.R.drawable.ic_media_ff),
            forwardLabel,
            forwardLabel,
            forwardIntent,
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(listOf(playPauseAction, forwardAction))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ uses setAutoEnterEnabled(true); keep onUserLeaveHint fallback for Android 8.0-11
        if (isActivePlayerPlaying &&
            supportsPip() &&
            Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S
        ) {
            runCatching {
                enterPictureInPictureMode(buildPipParams(isPlaying = true, autoEnter = false))
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
        syncPictureInPictureParams()
    }

    companion object {
        const val ACTION_PIP_PLAY_PAUSE = "com.example.omnistream.action.PIP_PLAY_PAUSE"
        const val ACTION_PIP_FORWARD_10S = "com.example.omnistream.action.PIP_FORWARD_10S"
        private const val REQUEST_CODE_PIP_PLAY_PAUSE = 4101
        private const val REQUEST_CODE_PIP_FORWARD_10S = 4102
    }
}
