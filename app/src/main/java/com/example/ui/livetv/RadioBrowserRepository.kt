package com.example.ui.livetv

import com.example.core.UrlSecurity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

data class RadioStationItem(
    val stationUuid: String,
    val name: String,
    val streamUrl: String,
    val faviconUrl: String?,
    val country: String,
    val tags: List<String>,
    val bitrateKbps: Int,
    val votes: Int,
) {
    val isLoFiOrChill: Boolean
        get() = tags.any { t ->
            t.contains("lofi", ignoreCase = true) ||
                t.contains("lo-fi", ignoreCase = true) ||
                t.contains("chill", ignoreCase = true) ||
                t.contains("ambient", ignoreCase = true) ||
                t.contains("study", ignoreCase = true)
        } || name.contains("lofi", ignoreCase = true) || name.contains("chill", ignoreCase = true)

    val subtitleLabel: String
        get() = listOfNotNull(
            tags.firstOrNull()?.replaceFirstChar { it.uppercase() },
            country.takeIf { it.isNotBlank() },
            bitrateKbps.takeIf { it > 0 }?.let { "${it} kbps" },
        ).joinToString(" • ").ifBlank { "Live Radio" }
}

/**
 * Keyless Radio-Browser client fetching top-voted live HTTPS radio & lo-fi streams.
 */
class RadioBrowserRepository(
    private val httpClient: OkHttpClient,
) {
    suspend fun fetchTopStations(): List<RadioStationItem> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(TOP_VOTE_URL)
            .header("Accept", "application/json")
            .header("User-Agent", "OmniStream/1.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext emptyList()
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return@withContext emptyList()
            parseStationsJson(body)
        }
    }

    internal fun parseStationsJson(body: String): List<RadioStationItem> {
        val array = JSONArray(body)
        val out = mutableListOf<RadioStationItem>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val name = obj.optString("name").trim()
            if (name.isBlank()) continue
            val rawUrl = obj.optString("url_resolved").ifBlank { obj.optString("url") }.trim()
            val safeStream = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: continue
            val safeIcon = UrlSecurity.sanitizeHttpsUrlOrNull(obj.optString("favicon").trim())
            val tags = obj.optString("tags")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .take(4)

            out += RadioStationItem(
                stationUuid = obj.optString("stationuuid", "radio_$i").ifBlank { "radio_$i" },
                name = name,
                streamUrl = safeStream,
                faviconUrl = safeIcon,
                country = obj.optString("country").trim(),
                tags = tags,
                bitrateKbps = obj.optInt("bitrate", 0).coerceAtLeast(0),
                votes = obj.optInt("votes", 0).coerceAtLeast(0),
            )
        }
        return out.distinctBy { it.streamUrl }
    }

    companion object {
        const val TOP_VOTE_URL = "https://de1.api.radio-browser.info/json/stations/topvote/40"
    }
}
