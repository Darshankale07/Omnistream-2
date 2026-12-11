package com.example.core

import android.content.Context
import android.net.Uri
import com.example.data.repository.LibraryRepository
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.SubtitleLanguagePreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class BackupRestoreSummary(
    val restoredWatchlistCount: Int,
    val restoredPreferences: Boolean,
)

/**
 * Storage Access Framework (SAF) JSON Backup & Restore manager.
 *
 * Security Invariants:
 * - Exports ONLY user watchlist, watch history metadata, and non-sensitive consumer preferences.
 * - Strictly EXCLUDES all encrypted API keys (TMDB, Fanart, OpenSubtitles), Debrid tokens,
 *   Trakt OAuth tokens, and parental lock PIN hashes.
 * - Rejects files > 2 MB or malformed JSON on import.
 */
class SettingsBackupManager(
    private val context: Context,
    private val settingsStore: SecureSettingsStore,
    private val libraryRepository: LibraryRepository,
) {
    suspend fun buildExportJson(): String = withContext(Dispatchers.IO) {
        val watchlist = libraryRepository.watchlist.first()
        val amoled = settingsStore.amoledPureBlack.first()
        val quality = settingsStore.defaultVideoQuality.first()
        val audio = settingsStore.preferredAudioLanguage.first()
        val subtitle = settingsStore.preferredSubtitleLanguage.first()
        val wifiOnly = settingsStore.wifiOnlyDownloads.first()
        val eqPreset = settingsStore.defaultEqPreset.first()
        val watchRegion = settingsStore.watchRegion.first()

        val prefsObj = JSONObject()
            .put("amoledPureBlack", amoled)
            .put("defaultVideoQuality", quality)
            .put("preferredAudioLanguage", audio.name)
            .put("preferredSubtitleLanguage", subtitle.name)
            .put("wifiOnlyDownloads", wifiOnly)
            .put("defaultEqPreset", eqPreset)
            .put("watchRegion", watchRegion)

        val watchlistArr = JSONArray()
        watchlist.forEach { item ->
            watchlistArr.put(
                JSONObject()
                    .put("exactId", item.exactId)
                    .put("source", item.source.name)
                    .put("title", item.title)
                    .put("subtitle", item.subtitle)
                    .put("posterUrl", item.posterUrl ?: "")
                    .put("backdropUrl", item.backdropUrl ?: "")
                    .put("year", item.year ?: ""),
            )
        }

        JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("app", "OmniStream")
            .put("exportedAt", System.currentTimeMillis())
            .put("preferences", prefsObj)
            .put("watchlist", watchlistArr)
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
        require(version == SCHEMA_VERSION) { "Unsupported backup schema version." }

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
            prefs.optString("preferredSubtitleLanguage").takeIf { it.isNotBlank() }?.let { raw ->
                SubtitleLanguagePreference.entries.firstOrNull { it.name == raw }?.let {
                    settingsStore.savePreferredSubtitleLanguage(it)
                }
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
            restoredPrefs = true
        }

        var restoredCount = 0
        val wlArray = root.optJSONArray("watchlist")
        if (wlArray != null) {
            val existingKeys = libraryRepository.watchlist.first().map { it.mediaKey }.toSet()
            val maxItems = wlArray.length().coerceAtMost(500)
            for (i in 0 until maxItems) {
                val obj = wlArray.optJSONObject(i) ?: continue
                val exactId = obj.optString("exactId").trim()
                val source = MediaSource.fromNameOrNull(obj.optString("source").trim()) ?: continue
                val title = obj.optString("title").trim()
                if (exactId.isBlank() || title.isBlank()) continue
                val mediaItem = MediaItem(
                    exactId = exactId,
                    source = source,
                    title = title,
                    subtitle = obj.optString("subtitle").trim(),
                    posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("posterUrl")),
                    backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("backdropUrl")),
                    year = obj.optString("year").trim().takeIf { it.isNotBlank() },
                )
                if (mediaItem.mediaKey !in existingKeys) {
                    libraryRepository.toggleWatchlist(mediaItem)
                    restoredCount++
                }
            }
        }

        BackupRestoreSummary(
            restoredWatchlistCount = restoredCount,
            restoredPreferences = restoredPrefs,
        )
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_BACKUP_BYTES = 2 * 1024 * 1024 // 2 MB cap
    }
}
