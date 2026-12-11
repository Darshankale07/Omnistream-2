package com.example.ui.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.media3.ui.PlayerView
import com.example.core.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Video calibration settings: Contrast (0.5..1.5), Saturation (0.0..2.0),
 * and Eye-Care Night Warmth (0.0..1.0).
 */
data class VideoCalibrationState(
    val contrast: Float = 1.0f,
    val saturation: Float = 1.0f,
    val nightWarmth: Float = 0.0f,
) {
    val isModified: Boolean
        get() = contrast != 1.0f || saturation != 1.0f || nightWarmth > 0.01f

    /**
     * Builds a 4x5 Android ColorMatrix combining saturation, contrast, and warm blue-light reduction.
     */
    fun toAndroidColorMatrix(): ColorMatrix {
        val sat = saturation.coerceIn(0f, 2f)
        val c = contrast.coerceIn(0.5f, 1.5f)
        val w = nightWarmth.coerceIn(0f, 1f)

        val satMatrix = ColorMatrix().apply { setSaturation(sat) }
        val translate = (-0.5f * c + 0.5f) * 255f
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, translate,
                0f, c, 0f, 0f, translate,
                0f, 0f, c, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        // Warm eye-care filter gently attenuates blue channel and softens green
        val warmthMatrix = ColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f - (w * 0.12f), 0f, 0f, 0f,
                0f, 0f, 1f - (w * 0.38f), 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )

        val combined = ColorMatrix()
        combined.postConcat(satMatrix)
        combined.postConcat(contrastMatrix)
        combined.postConcat(warmthMatrix)
        return combined
    }

    /**
     * Applies RenderEffect on API 31+ to the given PlayerView surface container when supported.
     */
    fun applyToViewIfSupported(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isModified) {
                val filter = ColorMatrixColorFilter(toAndroidColorMatrix())
                view.setRenderEffect(RenderEffect.createColorFilterEffect(filter))
            } else {
                view.setRenderEffect(null)
            }
        }
    }
}

/**
 * A-B Repeat Loop state machine for looping a segment during language learning or scene replay.
 */
data class AbRepeatLoopState(
    val pointAMs: Long? = null,
    val pointBMs: Long? = null,
) {
    val isActive: Boolean
        get() = pointAMs != null && pointBMs != null && pointBMs > pointAMs

    fun toggleStep(currentPositionMs: Long): AbRepeatLoopState {
        val pos = currentPositionMs.coerceAtLeast(0L)
        return when {
            pointAMs == null -> copy(pointAMs = pos, pointBMs = null)
            pointBMs == null -> {
                if (pos > pointAMs + 500L) {
                    copy(pointBMs = pos)
                } else {
                    // User tapped before point A: swap cleanly so A < B
                    AbRepeatLoopState(pointAMs = pos, pointBMs = pointAMs + 1_000L)
                }
            }
            else -> AbRepeatLoopState()
        }
    }

    fun shouldLoopBackToA(currentPositionMs: Long): Boolean {
        val a = pointAMs ?: return false
        val b = pointBMs ?: return false
        return b > a && currentPositionMs >= b
    }

    fun clear(): AbRepeatLoopState = AbRepeatLoopState()
}

enum class SleepTimerOption(
    val label: String,
    val durationMs: Long?,
) {
    OFF("Off", null),
    MIN_15("15 min", 15 * 60_000L),
    MIN_30("30 min", 30 * 60_000L),
    MIN_45("45 min", 45 * 60_000L),
    MIN_60("60 min", 60 * 60_000L),
    END_OF_EPISODE("End of episode", -1L),
}

sealed interface ScreenshotResult {
    data class Saved(val displayName: String) : ScreenshotResult
    data class Failed(val reason: String) : ScreenshotResult
}

/**
 * Captures the current video frame via PixelCopy (SurfaceView) or TextureView.bitmap and saves
 * a PNG into Pictures/OmniStream using Scoped Storage (MediaStore.Images.Media) with zero
 * legacy storage permissions.
 */
object FrameScreenshotCapturer {

    private const val TAG = "FrameScreenshot"

    fun captureFrameBitmap(
        playerView: PlayerView,
        onCaptured: (Bitmap?) -> Unit,
    ) {
        val surface = playerView.videoSurfaceView
        if (surface is TextureView) {
            val bmp = runCatching { surface.bitmap }.getOrNull()
            onCaptured(bmp)
            return
        }
        if (surface is SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val width = surface.width
            val height = surface.height
            if (width <= 0 || height <= 0 || !surface.holder.surface.isValid) {
                onCaptured(null)
                return
            }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(
                    surface,
                    bitmap,
                    { copyResult ->
                        if (copyResult == PixelCopy.SUCCESS) {
                            onCaptured(bitmap)
                        } else {
                            bitmap.recycle()
                            onCaptured(null)
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
            } catch (e: Exception) {
                AppLogger.w(TAG, "PixelCopy failed", e)
                bitmap.recycle()
                onCaptured(null)
            }
            return
        }
        onCaptured(null)
    }

    suspend fun saveBitmapToPictures(
        context: Context,
        bitmap: Bitmap,
        rawTitle: String,
    ): ScreenshotResult = withContext(Dispatchers.IO) {
        val safeTitle = sanitizeFileSlug(rawTitle)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "OmniStream_${safeTitle}_$stamp.png"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/OmniStream",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext ScreenshotResult.Failed("MediaStore insert returned null")

        return@withContext try {
            resolver.openOutputStream(uri)?.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("PNG compression failed")
                }
            } ?: throw IOException("Unable to open output stream")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publish = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
            }
            ScreenshotResult.Saved(displayName)
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed saving frame screenshot", e)
            runCatching { resolver.delete(uri, null, null) }
            ScreenshotResult.Failed(e.message ?: "Save error")
        } finally {
            bitmap.recycle()
        }
    }

    internal fun sanitizeFileSlug(rawTitle: String): String {
        val cleaned = rawTitle.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_')
        return cleaned.take(28).ifBlank { "Frame" }
    }
}
