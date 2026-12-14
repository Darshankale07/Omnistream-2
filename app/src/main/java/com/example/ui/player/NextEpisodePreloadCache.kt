package com.example.ui.player

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.core.UrlSecurity
import com.example.domain.model.MediaSource
import com.example.domain.model.ResolvedPlayback
import java.util.concurrent.ConcurrentHashMap

/**
 * Snapshot of a pre-resolved next episode stream (winning verified primary URL + backup mirror queue)
 * stored in memory with a strict 10-minute TTL so tapping Next Episode or Autoplay Next starts
 * instantaneously without waiting on provider resolution.
 */
data class PreResolvedEpisodeEntry(
    val cacheKey: String,
    val playback: ResolvedPlayback,
    val resolvedAtMs: Long,
    val isOffline: Boolean,
)

/**
 * Thread-safe, TTL-enforced in-memory cache + trigger policy for background Next-Episode
 * stream pre-resolution.
 */
class NextEpisodePreloadCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = ConcurrentHashMap<String, PreResolvedEpisodeEntry>()

    fun put(
        cacheKey: String,
        playback: ResolvedPlayback,
        isOffline: Boolean = playback.isOfflinePlayback,
    ) {
        val safeUrl = if (isOffline && playback.streamUrl.startsWith("content://", ignoreCase = true)) {
            playback.streamUrl
        } else {
            UrlSecurity.sanitizeHttpsUrlOrNull(playback.streamUrl)
        } ?: return

        entries[cacheKey] = PreResolvedEpisodeEntry(
            cacheKey = cacheKey,
            playback = playback.copy(streamUrl = safeUrl),
            resolvedAtMs = clock(),
            isOffline = isOffline,
        )
    }

    /**
     * Peeks at a cached entry without removing it, returning `null` and evicting if expired.
     */
    fun peekIfValid(cacheKey: String): PreResolvedEpisodeEntry? {
        val entry = entries[cacheKey] ?: return null
        if (isExpired(entry)) {
            entries.remove(cacheKey, entry)
            return null
        }
        return entry
    }

    /**
     * Atomically consumes a valid pre-resolved entry if within the 10-minute TTL window.
     */
    fun consumeIfValid(cacheKey: String): PreResolvedEpisodeEntry? {
        val entry = entries.remove(cacheKey) ?: return null
        return if (isExpired(entry)) null else entry
    }

    fun invalidate(cacheKey: String) {
        entries.remove(cacheKey)
    }

    fun clear() {
        entries.clear()
    }

    private fun isExpired(entry: PreResolvedEpisodeEntry): Boolean {
        if (entry.isOffline) return false
        val ageMs = clock() - entry.resolvedAtMs
        return ageMs < 0L || ageMs >= ttlMs
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 10L * 60L * 1_000L // 10 minutes
        const val TRIGGER_COMPLETION_RATIO: Double = 0.80
        const val TRIGGER_REMAINING_THRESHOLD_MS: Long = 3L * 60L * 1_000L // 3 minutes

        fun buildEpisodeKey(
            source: MediaSource,
            exactId: String,
            seasonNumber: Int?,
            episodeNumber: Int,
            animeAudioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
        ): String {
            val trackSuffix = if (source.isAnime) ":${animeAudioTrack.name}" else ""
            return "${source.name}:${exactId.trim()}:s${seasonNumber ?: 0}:e$episodeNumber$trackSuffix"
        }

        /**
         * Returns true once playback has passed 80% completion OR has <= 3 minutes remaining.
         */
        fun shouldTriggerPreResolution(
            positionMs: Long,
            durationMs: Long,
            hasNextEpisode: Boolean,
            isLive: Boolean,
            isEpisodic: Boolean,
        ): Boolean {
            if (isLive || !isEpisodic || !hasNextEpisode) return false
            if (durationMs <= 0L || positionMs <= 0L) return false
            val progressRatio = positionMs.toDouble() / durationMs.toDouble()
            val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
            return progressRatio >= TRIGGER_COMPLETION_RATIO || remainingMs <= TRIGGER_REMAINING_THRESHOLD_MS
        }
    }
}
