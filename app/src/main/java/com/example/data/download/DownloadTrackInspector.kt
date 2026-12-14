package com.example.data.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadHelper
import com.example.anime.ui.player.AnimeHttpDataSourceBuilder
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.ui.player.ExoPlayerHardeningConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume

data class InspectedAdaptiveTracks(
    val qualities: List<DownloadQualityChoice>,
    val audioChoices: List<DownloadAudioChoice>,
)

/**
 * Inspects adaptive HLS (`.m3u8`) and DASH (`.mpd`) manifests via Media3 [DownloadHelper.Factory]
 * backed by OmniStream's DoH-enabled [OkHttpClient], per-stream HTTP headers, and
 * [io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory], extracting real
 * selectable video renditions (`1080p`, `720p`, `480p (Data Saver)`), estimated file sizes, and
 * embedded audio tracks (prioritizing Hindi when available).
 */
@OptIn(UnstableApi::class)
class DownloadTrackInspector(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val hostHeaderRulesProvider: ((String) -> Map<String, String>)? = null,
) {
    suspend fun inspectAdaptiveManifest(
        streamUrl: String,
        mimeType: String,
        headers: Map<String, String>,
        expectedDurationSeconds: Long? = null,
        timeoutMs: Long = DEFAULT_INSPECT_TIMEOUT_MS,
    ): InspectedAdaptiveTracks? {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(streamUrl) ?: return null
        val lower = safeUrl.lowercase(Locale.US)
        val isAdaptive = mimeType.equals(MimeTypes.APPLICATION_M3U8, ignoreCase = true) ||
            mimeType.equals(MimeTypes.APPLICATION_MPD, ignoreCase = true) ||
            lower.contains(".m3u8") ||
            lower.contains(".mpd")
        if (!isAdaptive) return null

        val normalizedMime = if (mimeType.equals(MimeTypes.APPLICATION_MPD, ignoreCase = true) || lower.contains(".mpd")) {
            MimeTypes.APPLICATION_MPD
        } else {
            MimeTypes.APPLICATION_M3U8
        }

        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine<InspectedAdaptiveTracks?> { continuation ->
                    val dataSourceFactory = AnimeHttpDataSourceBuilder.createDynamicHttpDataSourceFactory(
                        headersProvider = { headers },
                        okHttpClient = httpClient,
                        hostHeaderRulesProvider = hostHeaderRulesProvider,
                    )
                    val renderersFactory = ExoPlayerHardeningConfig.buildNextRenderersFactory(context)
                    val mediaItem = MediaItem.Builder()
                        .setUri(Uri.parse(safeUrl))
                        .setMimeType(normalizedMime)
                        .build()

                    val helper = runCatching {
                        DownloadHelper.Factory()
                            .setDataSourceFactory(dataSourceFactory)
                            .setRenderersFactory(renderersFactory)
                            .create(mediaItem)
                    }.getOrNull()

                    if (helper == null) {
                        if (continuation.isActive) continuation.resume(null)
                        return@suspendCancellableCoroutine
                    }

                    continuation.invokeOnCancellation {
                        runCatching { helper.release() }
                    }

                    helper.prepare(object : DownloadHelper.Callback {
                        override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                            val extracted = runCatching {
                                extractChoicesFromHelper(
                                    helper = helper,
                                    streamUrl = safeUrl,
                                    mimeType = normalizedMime,
                                    expectedDurationSeconds = expectedDurationSeconds,
                                )
                            }.onFailure { err ->
                                AppLogger.w("DownloadTrackInspector", "Failed parsing DownloadHelper tracks", err)
                            }.getOrNull()
                            runCatching { helper.release() }
                            if (continuation.isActive) continuation.resume(extracted)
                        }

                        override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                            AppLogger.w("DownloadTrackInspector", "DownloadHelper prepare error", e)
                            runCatching { helper.release() }
                            if (continuation.isActive) continuation.resume(null)
                        }
                    })
                }
            }
        }
    }

    private fun extractChoicesFromHelper(
        helper: DownloadHelper,
        streamUrl: String,
        mimeType: String,
        expectedDurationSeconds: Long?,
    ): InspectedAdaptiveTracks? {
        if (helper.periodCount <= 0) return null
        val mapped = helper.getMappedTrackInfo(0)
        val durationSec = expectedDurationSeconds?.takeIf { it > 0L } ?: 2_700L

        val videoChoices = mutableListOf<DownloadQualityChoice>()
        val audioChoices = mutableListOf<DownloadAudioChoice>()
        val seenHeights = mutableSetOf<Int>()
        val seenAudioLangs = mutableSetOf<String>()

        for (rendererIndex in 0 until mapped.rendererCount) {
            val trackType = mapped.getRendererType(rendererIndex)
            val groups = mapped.getTrackGroups(rendererIndex)
            for (groupIndex in 0 until groups.length) {
                val group = groups.get(groupIndex)
                for (trackIndex in 0 until group.length) {
                    val format = group.getFormat(trackIndex)
                    when (trackType) {
                        C.TRACK_TYPE_VIDEO -> {
                            val height = format.height.takeIf { it > 0 } ?: continue
                            val bucketHeight = when {
                                height >= 1000 -> 1080
                                height >= 680 -> 720
                                height >= 440 -> 480
                                else -> 360
                            }
                            if (!seenHeights.add(bucketHeight)) continue
                            val bitrate = format.bitrate.takeIf { it > 0 }
                            val estimatedBytes = bitrate?.let { (it.toLong() * durationSec) / 8L }
                            val isSaver = bucketHeight <= 480
                            val label = when (bucketHeight) {
                                1080 -> "1080p"
                                720 -> "720p"
                                480 -> "480p (Data Saver)"
                                else -> "${bucketHeight}p (Data Saver)"
                            }
                            videoChoices += DownloadQualityChoice(
                                id = "hls_${bucketHeight}p",
                                label = label,
                                streamUrl = streamUrl,
                                mimeType = mimeType,
                                estimatedBytes = estimatedBytes,
                                isDataSaver = isSaver,
                                resolutionHeight = bucketHeight,
                                streamKeys = listOf(DownloadStreamKeySpec(0, groupIndex, trackIndex)),
                            )
                        }

                        C.TRACK_TYPE_AUDIO -> {
                            val langCode = format.language?.lowercase(Locale.US)?.trim().orEmpty()
                            val labelRaw = format.label?.trim().orEmpty()
                            val isHindi = langCode == "hi" || langCode == "hin" ||
                                labelRaw.contains("hindi", ignoreCase = true)
                            val displayLabel = when {
                                isHindi -> "Hindi"
                                langCode == "en" || langCode == "eng" || labelRaw.contains("english", ignoreCase = true) -> "English"
                                langCode == "ja" || langCode == "jpn" || labelRaw.contains("japanese", ignoreCase = true) -> "Japanese"
                                labelRaw.isNotBlank() -> labelRaw
                                langCode.isNotBlank() -> Locale(langCode).displayLanguage.replaceFirstChar { it.uppercase() }
                                else -> "Original Audio"
                            }
                            if (!seenAudioLangs.add(displayLabel.lowercase(Locale.US))) continue
                            audioChoices += DownloadAudioChoice(
                                id = "embedded_audio_${langCode.ifBlank { trackIndex.toString() }}",
                                label = displayLabel,
                                languageCode = langCode.ifBlank { null },
                                streamUrl = null, // Embedded in manifest; selected via StreamKey
                                mimeType = null,
                                streamKeys = listOf(DownloadStreamKeySpec(0, groupIndex, trackIndex)),
                                isHindi = isHindi,
                            )
                        }
                    }
                }
            }
        }

        val sortedQualities = videoChoices.sortedByDescending { it.resolutionHeight ?: 0 }
        val sortedAudio = audioChoices.sortedWith(
            compareByDescending<DownloadAudioChoice> { it.isHindi }
                .thenBy { it.label },
        )
        if (sortedQualities.isEmpty() && sortedAudio.isEmpty()) return null
        return InspectedAdaptiveTracks(
            qualities = sortedQualities,
            audioChoices = sortedAudio,
        )
    }

    companion object {
        private const val DEFAULT_INSPECT_TIMEOUT_MS = 5_000L
    }
}
