package com.example.ui.splash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.OmniStreamLogoMark
import com.example.ui.components.OmniStreamWordmark
import com.example.ui.theme.BrandElectricBlue
import com.example.ui.theme.BrandVividViolet
import kotlinx.coroutines.delay

/**
 * Fast (<700ms total) Midnight Glass vector splash transition opening directly to Home.
 */
@Composable
fun VectorSplashOverlay(
    visible: Boolean,
    onFinished: () -> Unit,
) {
    var revealed by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            revealed = true
            delay(SPLASH_HOLD_MS)
            onFinished()
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (revealed) 1f else 0.88f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "splash_scale",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "splash_alpha",
    )

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(durationMillis = SPLASH_EXIT_MS)),
        modifier = Modifier
            .fillMaxSize()
            .testTag("vector_splash_overlay"),
    ) {
        val bg = MaterialTheme.colorScheme.background

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            BrandVividViolet.copy(alpha = 0.20f),
                            BrandElectricBlue.copy(alpha = 0.08f),
                            bg,
                        ),
                        radius = 760f,
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .scale(scale)
                    .alpha(contentAlpha),
            ) {
                OmniStreamLogoMark(size = 84.dp)
                Spacer(modifier = Modifier.height(16.dp))
                OmniStreamWordmark(fontSize = 30.sp)
            }
        }
    }
}

private const val SPLASH_HOLD_MS = 440L
private const val SPLASH_EXIT_MS = 180
