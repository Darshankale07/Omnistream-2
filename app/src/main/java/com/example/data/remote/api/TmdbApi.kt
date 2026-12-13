package com.example.data.remote.api

import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

interface TmdbApi {
    @GET("trending/all/week")
    suspend fun getTrendingAll(
        @Query("include_adult") includeAdult: Boolean = false,
        @Query("page") page: Int = 1,
    ): TmdbPagedResponse

    @GET("movie/popular")
    suspend fun getPopularMovies(
        @Query("include_adult") includeAdult: Boolean = false,
        @Query("page") page: Int = 1,
    ): TmdbPagedResponse

    @GET("discover/movie")
    suspend fun discoverMovies(
        @Query("with_original_language") originalLanguage: String? = null,
        @Query("with_genres") genres: String? = null,
        @Query("sort_by") sortBy: String = "popularity.desc",
        @Query("include_adult") includeAdult: Boolean = false,
        @Query("page") page: Int = 1,
    ): TmdbPagedResponse

    @GET("discover/tv")
    suspend fun discoverTv(
        @Query("with_original_language") originalLanguage: String? = null,
        @Query("with_genres") genres: String? = null,
        @Query("sort_by") sortBy: String = "popularity.desc",
        @Query("include_adult") includeAdult: Boolean = false,
        @Query("page") page: Int = 1,
    ): TmdbPagedResponse

    @GET("search/movie")
    suspend fun searchMovies(
        @Query("query") query: String,
        @Query("include_adult") includeAdult: Boolean = false,
        @Query("page") page: Int = 1,
    ): TmdbPagedResponse

    @GET("search/tv")
    suspend fun searchTv(
        @Query("query") query: String,
        @Query("include_adult") includeAdult: Boolean = false,
        @Query("page") page: Int = 1,
    ): TmdbPagedResponse

    @GET("movie/{movieId}")
    suspend fun getMovieDetails(
        @Path("movieId") movieId: Long,
        @Query("append_to_response") appendToResponse: String = "credits,similar,watch/providers,external_ids,videos,images,release_dates",
        @Query("include_adult") includeAdult: Boolean = false,
    ): TmdbDetailsDto

    @GET("tv/{tvId}")
    suspend fun getTvDetails(
        @Path("tvId") tvId: Long,
        @Query("append_to_response") appendToResponse: String = "credits,similar,watch/providers,external_ids,videos,images,content_ratings",
        @Query("include_adult") includeAdult: Boolean = false,
    ): TmdbDetailsDto

    @GET("tv/{tvId}/season/{seasonNumber}")
    suspend fun getTvSeasonDetails(
        @Path("tvId") tvId: Long,
        @Path("seasonNumber") seasonNumber: Int,
        @Query("include_adult") includeAdult: Boolean = false,
    ): TmdbSeasonDetailsDto

    @GET("collection/{collectionId}")
    suspend fun getCollectionDetails(
        @Path("collectionId") collectionId: Long,
        @Query("include_adult") includeAdult: Boolean = false,
    ): TmdbCollectionDetailsDto
}
