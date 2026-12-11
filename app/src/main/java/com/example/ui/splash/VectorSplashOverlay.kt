package com.example.ui.splash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import kotlinx.coroutines.delay

/**
 * Fast (<700ms total) vector splash transition rendered while Home initializes underneath.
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
        targetValue = if (revealed) 1f else 0.86f,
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
        val primary = MaterialTheme.colorScheme.primary
        val secondary = MaterialTheme.colorScheme.secondary

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            primary.copy(alpha = 0.18f),
                            bg,
                        ),
                        radius = 720f,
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
                Canvas(modifier = Modifier.size(92.dp)) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension * 0.42f

                    // Outer orbital stream ring
                    drawCircle(
                        brush = Brush.sweepGradient(listOf(primary, secondary, primary)),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
                    )

                    // Inner play prism vector
                    val triPath = Path().apply {
                        moveTo(center.x - radius * 0.24f, center.y - radius * 0.36f)
                        lineTo(center.x + radius * 0.42f, center.y)
                        lineTo(center.x - radius * 0.24f, center.y + radius * 0.36f)
                        close()
                    }
                    drawPath(
                        path = triPath,
                        brush = Brush.linearGradient(
                            colors = listOf(primary, Color.White),
                            start = Offset(center.x - radius * 0.3f, center.y - radius * 0.3f),
                            end = Offset(center.x + radius * 0.4f, center.y + radius * 0.3f),
                        ),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }
}

private const val SPLASH_HOLD_MS = 440L
private const val SPLASH_EXIT_MS = 180
