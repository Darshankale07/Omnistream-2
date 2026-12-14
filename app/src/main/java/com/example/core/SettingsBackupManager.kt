package com.example.core

import android.content.Context
import android.net.Uri
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.data.local.dao.ContentReactionDao
import com.example.data.local.dao.EpisodeProgressDao
import com.example.data.local.dao.PlaybackHistoryDao
import com.example.data.local.entity.ContentReactionEntity
import com.example.data.local.entity.ContentReactionType
import com.example.data.local.entity.EpisodeProgressEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.remote.DohProviderOption
import com.example.data.repository.LibraryRepository
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.player.SubtitleBgOpacityOption
import com.example.ui.player.SubtitleColorOption
import com.example.ui.player.SubtitleSizeOption
import com.example.ui.player.SubtitleStylePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class BackupRestoreSummary(
    val restoredWatchlistCount: Int,
    val restoredPreferences: Boolean,
    val restoredWatchHistoryCount: Int = 0,
    val restoredEpisodeProgressCount: Int = 0,
    val restoredReactionsCount: Int = 0,
) {
    fun toUserMessage(): String {
        val parts = mutableListOf<String>()
        if (restoredWatchlistCount > 0) parts += "$restoredWatchlistCount My List"
        if (restoredWatchHistoryCount > 0) parts += "$restoredWatchHistoryCount Watch History"
        if (restoredEpisodeProgressCount > 0) parts += "$restoredEpisodeProgressCount episode progress"
        if (restoredReactionsCount > 0) parts += "$restoredReactionsCount reactions"
        if (restoredPreferences) parts += "preferences"
        return if (parts.isEmpty()) {
            "Backup verified — everything was already up to date."
        } else {
            "Restored ${parts.joinToString(", ")}."
        }
    }
}

/**
 * Storage Access Framework (SAF) JSON Backup & Restore manager (Schema v2, backward-compatible with v1).
 *
 * Security & Isolation Invariants:
 * - Exports ONLY My List (`watchlist`), Watch History (`watchHistory` / `playback_history`),
 *   Episode Progress (`episodeProgress`), Content Reactions (`reactions`), and non-sensitive consumer preferences.
 * - Keeps `watchHistory` strictly separate from `watchlist` (restoring watch history NEVER mutates My List,
 *   and restoring My List NEVER mutates watch history).
 * - Strictly EXCLUDES all encrypted API keys (TMDB, Fanart, OpenSubtitles), Debrid tokens,
 *   Trakt OAuth tokens, and parental lock PIN hashes.
 * - Rejects files > 2 MB or malformed JSON on import.
 */
class SettingsBackupManager(
    private val context: Context,
    private val settingsStore: SecureSettingsStore,
    private val libraryRepository: LibraryRepository,
    private val playbackHistoryDao: PlaybackHistoryDao? = null,
    private val episodeProgressDao: EpisodeProgressDao? = null,
    private val contentReactionDao: ContentReactionDao? = null,
) {
    suspend fun buildExportJson(): String = withContext(Dispatchers.IO) {
        val watchlist = libraryRepository.watchlist.first()
        val watchHistory = playbackHistoryDao?.getAllSnapshot().orEmpty()
        val episodeProgress = episodeProgressDao?.getAllSnapshot().orEmpty()
        val reactions = contentReactionDao?.getAllSnapshot().orEmpty()

        val amoled = settingsStore.amoledPureBlack.first()
        val quality = settingsStore.defaultVideoQuality.first()
        val audio = settingsStore.preferredAudioLanguage.first()
        val animeAudio = settingsStore.animeAudioMode.first()
        val subtitle = settingsStore.preferredSubtitleLanguage.first()
        val subtitleStyle = settingsStore.subtitleStyle.first()
        val dohProvider = settingsStore.dohProvider.first()
        val wifiOnly = settingsStore.wifiOnlyDownloads.first()
        val eqPreset = settingsStore.defaultEqPreset.first()
        val watchRegion = settingsStore.watchRegion.first()
        val autoplayNext = settingsStore.autoplayNextEpisode.first()
        val skipIntro = settingsStore.skipIntroEnabled.first()
        val autoSkip = settingsStore.autoSkipIntrosAndRecaps.first()
        val mobileDataSaver = settingsStore.mobileDataSaverEnabled.first()
        val mobileDataCap = settingsStore.mobileDataSaverMaxQuality.first()

        val prefsObj = JSONObject()
            .put("amoledPureBlack", amoled)
            .put("defaultVideoQuality", quality)
            .put("preferredAudioLanguage", audio.name)
            .put("animeAudioMode", animeAudio.name)
            .put("preferredSubtitleLanguage", subtitle.name)
            .put("subtitleSize", subtitleStyle.size.name)
            .put("subtitleColor", subtitleStyle.color.name)
            .put("subtitleBgOpacity", subtitleStyle.backgroundOpacity.name)
            .put("dohProvider", dohProvider.id)
            .put("wifiOnlyDownloads", wifiOnly)
            .put("defaultEqPreset", eqPreset)
            .put("watchRegion", watchRegion)
            .put("autoplayNextEpisode", autoplayNext)
            .put("skipIntroEnabled", skipIntro)
            .put("autoSkipIntrosAndRecaps", autoSkip)
            .put("mobileDataSaverEnabled", mobileDataSaver)
            .put("mobileDataSaverMaxQuality", mobileDataCap)

        val watchlistArr = JSONArray()
        watchlist.forEach { item ->
            watchlistArr.put(
                JSONObject()
                    .put("exactId", item.exactId)
                    .put("source", item.source.name)
                    .put("title", item.title)
                    .put("subtitle", item.subtitle)
                    .put("overview", item.overview)
                    .put("posterUrl", item.posterUrl ?: "")
                    .put("backdropUrl", item.backdropUrl ?: "")
                    .put("year", item.year ?: "")
                    .put("rating", item.rating ?: JSONObject.NULL)
                    .put("durationSeconds", item.durationSeconds ?: JSONObject.NULL),
            )
        }

        val watchHistoryArr = JSONArray()
        watchHistory.forEach { entry ->
            watchHistoryArr.put(
                JSONObject()
                    .put("mediaKey", entry.mediaKey)
                    .put("exactId", entry.exactId)
                    .put("source", entry.source)
                    .put("title", entry.title)
                    .put("subtitle", entry.subtitle)
                    .put("posterUrl", entry.posterUrl ?: "")
                    .put("backdropUrl", entry.backdropUrl ?: "")
                    .put("positionMs", entry.positionMs)
                    .put("durationMs", entry.durationMs)
                    .put("isLive", entry.isLive)
                    .put("completed", entry.completed)
                    .put("lastWatchedAt", entry.lastWatchedAt)
                    .put("seasonNumber", entry.seasonNumber ?: JSONObject.NULL)
                    .put("episodeNumber", entry.episodeNumber ?: JSONObject.NULL)
                    .put("episodeId", entry.episodeId ?: "")
                    .put("totalEpisodes", entry.totalEpisodes ?: JSONObject.NULL),
            )
        }

        val episodeProgressArr = JSONArray()
        episodeProgress.forEach { ep ->
            episodeProgressArr.put(
                JSONObject()
                    .put("episodeKey", ep.episodeKey)
                    .put("mediaKey", ep.mediaKey)
                    .put("seasonNumber", ep.seasonNumber)
                    .put("episodeNumber", ep.episodeNumber)
                    .put("episodeTitle", ep.episodeTitle)
                    .put("positionMs", ep.positionMs)
                    .put("durationMs", ep.durationMs)
                    .put("watched", ep.watched)
                    .put("updatedAt", ep.updatedAt),
            )
        }

        val reactionsArr = JSONArray()
        reactions.forEach { rx ->
            reactionsArr.put(
                JSONObject()
                    .put("mediaId", rx.mediaId)
                    .put("mediaType", rx.mediaType)
                    .put("title", rx.title)
                    .put("reaction", rx.reaction)
                    .put("genresJson", rx.genresJson)
                    .put("language", rx.language)
                    .put("studioOrCast", rx.studioOrCast)
                    .put("updatedAt", rx.updatedAt),
            )
        }

        JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("app", "OmniStream")
            .put("exportedAt", System.currentTimeMillis())
            .put("preferences", prefsObj)
            .put("watchlist", watchlistArr)
            .put("watchHistory", watchHistoryArr)
            .put("episodeProgress", episodeProgressArr)
            .put("reactions", reactionsArr)
            .toString(2)
    }

    suspend fun exportToUri(uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildExportJson()
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: error("Unable to open destination file.")
        }
    }

    suspend fun importFromUri(uri: Uri): Result<BackupRestoreSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(MAX_BACKUP_BYTES + 1)
                var total = 0
                while (total < buffer.size) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read <= 0) break
                    total += read
                }
                if (total > MAX_BACKUP_BYTES) {
                    error("Backup file exceeds the 2 MB safety limit.")
                }
                buffer.copyOf(total)
            } ?: error("Unable to read backup file.")
            restoreFromJson(bytes.toString(Charsets.UTF_8))
        }
    }

    suspend fun restoreFromJson(rawJson: String): BackupRestoreSummary = withContext(Dispatchers.IO) {
        if (rawJson.length > MAX_BACKUP_BYTES) {
            error("Backup payload exceeds the 2 MB safety limit.")
        }
        val root = JSONObject(rawJson)
        val version = root.optInt("schemaVersion", -1)
        require(version in SUPPORTED_SCHEMA_VERSIONS) {
            "Unsupported backup schema version ($version)."
        }

        var restoredPrefs = false
        root.optJSONObject("preferences")?.let { prefs ->
            if (prefs.has("amoledPureBlack")) {
                settingsStore.setAmoledPureBlack(prefs.optBoolean("amoledPureBlack", false))
            }
            prefs.optString("defaultVideoQuality").takeIf { it.isNotBlank() }?.let {
                settingsStore.setDefaultVideoQuality(it)
            }
            prefs.optString("preferredAudioLanguage").takeIf { it.isNotBlank() }?.let { raw ->
                AudioLanguagePreference.entries.firstOrNull { it.name == raw }?.let {
                    settingsStore.savePreferredAudioLanguage(it)
                }
            }
            prefs.optString("animeAudioMode").takeIf { it.isNotBlank() }?.let { raw ->
                AnimeAudioTrack.entries.firstOrNull { it.name == raw }?.let {
                    settingsStore.saveAnimeAudioMode(it)
                }
            }
            prefs.optString("preferredSubtitleLanguage").takeIf { it.isNotBlank() }?.let { raw ->
                SubtitleLanguagePreference.entries.firstOrNull { it.name == raw }?.let {
                    settingsStore.savePreferredSubtitleLanguage(it)
                }
            }
            val subSize = prefs.optString("subtitleSize").takeIf { it.isNotBlank() }
                ?.let { SubtitleSizeOption.fromNameOrDefault(it) }
            val subColor = prefs.optString("subtitleColor").takeIf { it.isNotBlank() }
                ?.let { SubtitleColorOption.fromNameOrDefault(it) }
            val subBg = prefs.optString("subtitleBgOpacity").takeIf { it.isNotBlank() }
                ?.let { SubtitleBgOpacityOption.fromNameOrDefault(it) }
            if (subSize != null || subColor != null || subBg != null) {
                val currentStyle = settingsStore.getSubtitleStyle()
                settingsStore.saveSubtitleStyle(
                    SubtitleStylePreferences(
                        size = subSize ?: currentStyle.size,
                        color = subColor ?: currentStyle.color,
                        backgroundOpacity = subBg ?: currentStyle.backgroundOpacity,
                    ),
                )
            }
            prefs.optString("dohProvider").takeIf { it.isNotBlank() }?.let { rawDoh ->
                val parsedDoh = DohProviderOption.fromIdOrDefault(rawDoh)
                settingsStore.saveDohProvider(parsedDoh)
            }
            if (prefs.has("wifiOnlyDownloads")) {
                settingsStore.setWifiOnlyDownloads(prefs.optBoolean("wifiOnlyDownloads", true))
            }
            prefs.optString("defaultEqPreset").takeIf { it.isNotBlank() }?.let {
                settingsStore.setDefaultEqPreset(it)
            }
            prefs.optString("watchRegion").takeIf { it.length == 2 }?.let {
                settingsStore.saveWatchRegion(it)
            }
            if (prefs.has("autoplayNextEpisode")) {
                settingsStore.setAutoplayNextEpisode(prefs.optBoolean("autoplayNextEpisode", true))
            }
            if (prefs.has("skipIntroEnabled")) {
                settingsStore.setSkipIntroEnabled(prefs.optBoolean("skipIntroEnabled", true))
            }
            if (prefs.has("autoSkipIntrosAndRecaps")) {
                settingsStore.setAutoSkipIntrosAndRecaps(prefs.optBoolean("autoSkipIntrosAndRecaps", false))
            }
            if (prefs.has("mobileDataSaverEnabled")) {
                settingsStore.setMobileDataSaverEnabled(prefs.optBoolean("mobileDataSaverEnabled", false))
            }
            if (prefs.has("mobileDataSaverMaxQuality")) {
                settingsStore.setMobileDataSaverMaxQuality(
                    prefs.optInt("mobileDataSaverMaxQuality", MobileDataSaverPolicy.DEFAULT_CAP_HEIGHT),
                )
            }
            restoredPrefs = true
        }

        // 1. Restore My List (`watchlist`) strictly into watchlist table
        var restoredWatchlistCount = 0
        val wlArray = root.optJSONArray("watchlist")
        if (wlArray != null) {
            val existingKeys = libraryRepository.watchlist.first().map { it.mediaKey }.toSet()
            val maxItems = wlArray.length().coerceAtMost(MAX_LIST_ITEMS)
            for (i in 0 until maxItems) {
                val obj = wlArray.optJSONObject(i) ?: continue
                val exactId = obj.optString("exactId").trim()
                val source = MediaSource.fromNameOrNull(obj.optString("source").trim()) ?: continue
                val title = obj.optString("title").trim()
                if (exactId.isBlank() || title.isBlank()) continue
                val rating = if (obj.has("rating") && !obj.isNull("rating")) {
                    obj.optDouble("rating").takeIf { !it.isNaN() }
                } else {
                    null
                }
                val durationSec = if (obj.has("durationSeconds") && !obj.isNull("durationSeconds")) {
                    obj.optLong("durationSeconds", -1L).takeIf { it > 0L }
                } else {
                    null
                }
                val mediaItem = MediaItem(
                    exactId = exactId,
                    source = source,
                    title = title,
                    subtitle = obj.optString("subtitle").trim(),
                    overview = obj.optString("overview").trim(),
                    posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("posterUrl")),
                    backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("backdropUrl")),
                    year = obj.optString("year").trim().takeIf { it.isNotBlank() },
                    rating = rating,
                    durationSeconds = durationSec,
                )
                if (mediaItem.mediaKey !in existingKeys) {
                    libraryRepository.toggleWatchlist(mediaItem)
                    restoredWatchlistCount++
                }
            }
        }

        // 2. Restore Watch History (`playback_history`) strictly separate from My List
        var restoredHistoryCount = 0
        val historyDao = playbackHistoryDao
        val historyArray = root.optJSONArray("watchHistory")
        if (historyDao != null && historyArray != null) {
            val maxItems = historyArray.length().coerceAtMost(MAX_LIST_ITEMS)
            for (i in 0 until maxItems) {
                val obj = historyArray.optJSONObject(i) ?: continue
                val exactId = obj.optString("exactId").trim()
                val source = MediaSource.fromNameOrNull(obj.optString("source").trim()) ?: continue
                val title = obj.optString("title").trim()
                if (exactId.isBlank() || title.isBlank()) continue
                val mediaKey = obj.optString("mediaKey").trim().ifBlank { "${source.name}:$exactId" }
                val incomingUpdatedAt = obj.optLong("lastWatchedAt", 0L).coerceAtLeast(1L)
                val existing = historyDao.getByMediaKey(mediaKey)
                if (existing != null && existing.lastWatchedAt >= incomingUpdatedAt) {
                    continue
                }
                val seasonNum = if (obj.has("seasonNumber") && !obj.isNull("seasonNumber")) {
                    obj.optInt("seasonNumber", 0).takeIf { it > 0 }
                } else {
                    null
                }
                val episodeNum = if (obj.has("episodeNumber") && !obj.isNull("episodeNumber")) {
                    obj.optInt("episodeNumber", 0).takeIf { it > 0 }
                } else {
                    null
                }
                val totalEps = if (obj.has("totalEpisodes") && !obj.isNull("totalEpisodes")) {
                    obj.optInt("totalEpisodes", 0).takeIf { it > 0 }
                } else {
                    null
                }
                historyDao.upsert(
                    PlaybackHistoryEntity(
                        mediaKey = mediaKey,
                        exactId = exactId,
                        source = source.name,
                        title = title,
                        subtitle = obj.optString("subtitle").trim(),
                        posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("posterUrl")),
                        backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("backdropUrl")),
                        positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                        durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                        isLive = obj.optBoolean("isLive", false),
                        completed = obj.optBoolean("completed", false),
                        lastWatchedAt = incomingUpdatedAt,
                        seasonNumber = seasonNum,
                        episodeNumber = episodeNum,
                        episodeId = obj.optString("episodeId").trim().takeIf { it.isNotBlank() },
                        totalEpisodes = totalEps,
                    ),
                )
                restoredHistoryCount++
            }
        }

        // 3. Restore Episode Progress (`episode_progress`)
        var restoredEpisodeCount = 0
        val epDao = episodeProgressDao
        val epArray = root.optJSONArray("episodeProgress")
        if (epDao != null && epArray != null) {
            val maxItems = epArray.length().coerceAtMost(MAX_EPISODE_ITEMS)
            for (i in 0 until maxItems) {
                val obj = epArray.optJSONObject(i) ?: continue
                val episodeKey = obj.optString("episodeKey").trim()
                val mediaKey = obj.optString("mediaKey").trim()
                val seasonNum = obj.optInt("seasonNumber", 0)
                val episodeNum = obj.optInt("episodeNumber", 0)
                if (episodeKey.isBlank() || mediaKey.isBlank() || seasonNum <= 0 || episodeNum <= 0) continue
                val updatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(1L)
                val existing = epDao.getEpisode(episodeKey)
                if (existing != null && existing.updatedAt >= updatedAt) continue
                epDao.upsert(
                    EpisodeProgressEntity(
                        episodeKey = episodeKey,
                        mediaKey = mediaKey,
                        seasonNumber = seasonNum,
                        episodeNumber = episodeNum,
                        episodeTitle = obj.optString("episodeTitle").trim(),
                        positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                        durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                        watched = obj.optBoolean("watched", false),
                        updatedAt = updatedAt,
                    ),
                )
                restoredEpisodeCount++
            }
        }

        // 4. Restore Content Reactions (`content_reactions`)
        var restoredReactionsCount = 0
        val rxDao = contentReactionDao
        val rxArray = root.optJSONArray("reactions")
        if (rxDao != null && rxArray != null) {
            val maxItems = rxArray.length().coerceAtMost(MAX_LIST_ITEMS)
            for (i in 0 until maxItems) {
                val obj = rxArray.optJSONObject(i) ?: continue
                val mediaId = obj.optString("mediaId").trim()
                val title = obj.optString("title").trim()
                val reactionType = ContentReactionType.fromNameOrNull(obj.optString("reaction").trim()) ?: continue
                if (mediaId.isBlank() || title.isBlank()) continue
                val updatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(1L)
                val existing = rxDao.getByMediaId(mediaId)
                if (existing != null && existing.updatedAt >= updatedAt) continue
                rxDao.upsert(
                    ContentReactionEntity(
                        mediaId = mediaId,
                        mediaType = obj.optString("mediaType").trim().ifBlank { "MOVIE" },
                        title = title,
                        reaction = reactionType.name,
                        genresJson = obj.optString("genresJson").trim().ifBlank { "[]" },
                        language = obj.optString("language").trim(),
                        studioOrCast = obj.optString("studioOrCast").trim(),
                        updatedAt = updatedAt,
                    ),
                )
                restoredReactionsCount++
            }
        }

        BackupRestoreSummary(
            restoredWatchlistCount = restoredWatchlistCount,
            restoredPreferences = restoredPrefs,
            restoredWatchHistoryCount = restoredHistoryCount,
            restoredEpisodeProgressCount = restoredEpisodeCount,
            restoredReactionsCount = restoredReactionsCount,
        )
    }

    companion object {
        const val SCHEMA_VERSION = 2
        val SUPPORTED_SCHEMA_VERSIONS = setOf(1, 2)
        const val MAX_BACKUP_BYTES = 2 * 1024 * 1024 // 2 MB cap
        private const val MAX_LIST_ITEMS = 1000
        private const val MAX_EPISODE_ITEMS = 2500
    }
}
