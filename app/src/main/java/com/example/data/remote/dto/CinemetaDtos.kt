package com.example.data.remote.dto

import com.squareup.moshi.Json

data class CinemetaCatalogResponseDto(
    val metas: List<CinemetaMetaDto> = emptyList(),
)

data class CinemetaMetaResponseDto(
    val meta: CinemetaMetaDto? = null,
)

data class CinemetaVideoDto(
    val id: String? = null,
    val title: String? = null,
    val name: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val number: Int? = null,
    val overview: String? = null,
    val description: String? = null,
    val thumbnail: String? = null,
    val released: String? = null,
)

data class CinemetaTrailerDto(
    val source: String? = null,
    val type: String? = null,
)

data class CinemetaTrailerStreamDto(
    val title: String? = null,
    val ytId: String? = null,
)

data class CinemetaMetaDto(
    val id: String? = null,
    @Json(name = "imdb_id") val imdbId: String? = null,
    @Json(name = "moviedb_id") val moviedbId: Long? = null,
    val type: String? = null,
    val name: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val year: String? = null,
    val imdbRating: String? = null,
    val runtime: String? = null,
    val genres: List<String>? = null,
    val cast: List<String>? = null,
    val director: List<String>? = null,
    val country: String? = null,
    val language: String? = null,
    val videos: List<CinemetaVideoDto>? = null,
    val trailers: List<CinemetaTrailerDto>? = null,
    val trailerStreams: List<CinemetaTrailerStreamDto>? = null,
)
