package com.example

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.navigation.OmniStreamRoot
import com.example.ui.player.WatchPartyDeepLinkParser
import com.example.ui.theme.OmniStreamTheme

class MainActivity : ComponentActivity() {

    private var isInPipMode by mutableStateOf(false)
    private var isActivePlayerPlaying: Boolean = false
    private var pendingWatchPartyCode by mutableStateOf<String?>(null)
    private var pendingOpenDownloads by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        handleIncomingIntent(intent)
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
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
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

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (isActivePlayerPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
    }
}
