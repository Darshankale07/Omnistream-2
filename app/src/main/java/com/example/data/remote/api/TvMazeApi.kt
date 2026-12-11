package com.example.data.remote.api

import com.example.data.remote.dto.TvMazeEpisodeDto
import com.example.data.remote.dto.TvMazeScheduleEntryDto
import com.example.data.remote.dto.TvMazeSearchResultDto
import com.example.data.remote.dto.TvMazeShowDto
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Keyless TVmaze HTTPS API used as an automatic fallback for TV Series search,
 * episode lists, and airing schedules whenever the TMDB proxy is unreachable or rate-limited.
 */
interface TvMazeApi {
    @GET("search/shows")
    suspend fun searchShows(
        @Query("q") query: String,
    ): List<TvMazeSearchResultDto>

    @GET("schedule")
    suspend fun getSchedule(
        @Query("country") country: String = "US",
    ): List<TvMazeScheduleEntryDto>

    @GET("shows")
    suspend fun getShows(
        @Query("page") page: Int = 0,
    ): List<TvMazeShowDto>

    @GET("shows/{id}")
    suspend fun getShowWithEpisodesAndCast(
        @Path("id") showId: Long,
        @Query("embed[]") embeds: List<String> = listOf("episodes", "cast"),
    ): TvMazeShowDto

    @GET("shows/{id}/episodes")
    suspend fun getEpisodes(
        @Path("id") showId: Long,
    ): List<TvMazeEpisodeDto>

    @GET("lookup/shows")
    suspend fun lookupShowByImdb(
        @Query("imdb") imdbId: String,
    ): TvMazeShowDto
}
