package com.example.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 64-entry LRU cache backed by AndroidX Palette that extracts a subtle ambient tint
 * from poster/backdrop artwork without ever stalling composition or leaking raw hex/debug info.
 */
object AmbientPaletteCache {

    const val MAX_CACHE_ENTRIES: Int = 64
    const val AMBIENT_WASH_ALPHA: Float = 0.14f

    private val cache = LruCache<String, Int>(MAX_CACHE_ENTRIES)

    fun getCachedColor(url: String): Color? {
        val argb = synchronized(cache) { cache.get(url) } ?: return null
        return Color(argb)
    }

    fun putCachedColor(url: String, color: Color) {
        val argb = android.graphics.Color.argb(
            255,
            (color.red * 255f).toInt().coerceIn(0, 255),
            (color.green * 255f).toInt().coerceIn(0, 255),
            (color.blue * 255f).toInt().coerceIn(0, 255),
        )
        synchronized(cache) { cache.put(url, argb) }
    }

    fun extractColorFromBitmap(bitmap: Bitmap): Color? {
        val safeBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
            runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return null
        } else {
            bitmap
        }
        val palette = runCatching {
            Palette.from(safeBitmap).maximumColorCount(12).generate()
        }.getOrNull() ?: return null
        val picked = palette.vibrantSwatch?.rgb
            ?: palette.mutedSwatch?.rgb
            ?: palette.darkVibrantSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: return null
        return Color(picked)
    }

    suspend fun loadAmbientColor(
        context: Context,
        imageUrl: String?,
        imageLoader: ImageLoader? = null,
    ): Color? {
        val key = imageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        getCachedColor(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            runCatching {
                val loader = imageLoader ?: coil.Coil.imageLoader(context)
                val req = ImageRequest.Builder(context)
                    .data(key)
                    .size(96, 96)
                    .allowHardware(false)
                    .build()
                val result = loader.execute(req) as? SuccessResult ?: return@runCatching null
                val bmp = (result.drawable as? BitmapDrawable)?.bitmap ?: return@runCatching null
                val extracted = extractColorFromBitmap(bmp) ?: return@runCatching null
                putCachedColor(key, extracted)
                extracted
            }.getOrNull()
        }
    }

    internal fun size(): Int = synchronized(cache) { cache.size() }

    internal fun clear() {
        synchronized(cache) { cache.evictAll() }
    }
}

/**
 * Remembers an ultra-subtle 14% ambient backdrop wash extracted from [imageUrl] via
 * [AmbientPaletteCache], smoothly animated across transitions.
 */
@Composable
fun rememberAmbientWashColor(
    imageUrl: String?,
    fallback: Color = CinemaAccentIndigo,
): Color {
    val context = LocalContext.current
    var targetColor by remember(imageUrl) {
        mutableStateOf(
            imageUrl?.let { AmbientPaletteCache.getCachedColor(it) } ?: fallback,
        )
    }
    LaunchedEffect(imageUrl) {
        if (imageUrl.isNullOrBlank()) {
            targetColor = fallback
            return@LaunchedEffect
        }
        val extracted = AmbientPaletteCache.loadAmbientColor(context, imageUrl)
        targetColor = extracted ?: fallback
    }
    val animated by animateColorAsState(
        targetValue = targetColor.copy(alpha = AmbientPaletteCache.AMBIENT_WASH_ALPHA),
        animationSpec = tween(durationMillis = 480),
        label = "ambient_palette_wash",
    )
    return animated
}
