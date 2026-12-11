package com.example.data.remote.api

import com.example.data.remote.dto.CinemetaCatalogResponseDto
import com.example.data.remote.dto.CinemetaMetaResponseDto
import retrofit2.http.GET
import retrofit2.http.Path

interface CinemetaApi {
    @GET("catalog/movie/top.json")
    suspend fun getTopMovies(): CinemetaCatalogResponseDto

    @GET("catalog/series/top.json")
    suspend fun getTopSeries(): CinemetaCatalogResponseDto

    @GET("catalog/{type}/top/search={query}.json")
    suspend fun searchCatalog(
        @Path("type") type: String,
        @Path(value = "query", encoded = true) encodedQuery: String,
    ): CinemetaCatalogResponseDto

    @GET("meta/{type}/{imdbId}.json")
    suspend fun getMeta(
        @Path("type") type: String,
        @Path("imdbId") imdbId: String,
    ): CinemetaMetaResponseDto
}
