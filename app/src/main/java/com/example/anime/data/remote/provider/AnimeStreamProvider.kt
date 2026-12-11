package com.example.anime.data.remote.provider

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.ProviderHealthResult

/**
 * Provider-adapter contract for episode & HLS (.m3u8) stream resolution mapped by exact anilistId
 * and exact episodeNumber.
 * New providers (Anivexa-API, amvstrm/api, or custom self-hosted backends) plug in cleanly via this interface.
 */
interface AnimeStreamProvider {
    val providerId: String

    suspend fun isConfigured(): Boolean

    suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    ): ProviderResult<List<AnimeEpisode>>

    suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
    ): ProviderResult<AnimeResolvedStream>

    suspend fun testConnection(overrideBaseUrl: String? = null): ProviderHealthResult
}

sealed interface ProviderResult<out T> {
    data class Success<T>(val data: T) : ProviderResult<T>
    data class Failure(
        val providerId: String,
        val reason: AnimeErrorReason,
    ) : ProviderResult<Nothing>
}

/**
 * Supplies resolved HTTPS base URLs for anime streaming providers (Anivexa primary, Miruro fallback).
 */
interface AnimeProviderEndpoints {
    suspend fun getAnivexaBaseUrl(): String?
    suspend fun getMiruroBaseUrl(): String?
}
