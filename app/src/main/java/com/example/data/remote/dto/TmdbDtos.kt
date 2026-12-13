package com.example.data.remote.dto

import com.squareup.moshi.Json

data class TmdbPagedResponse(
    val page: Int = 1,
    val results: List<TmdbMediaDto> = emptyList(),
)

data class TmdbMediaDto(
    val id: Long,
    @Json(name = "media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    @Json(name = "poster_path") val posterPath: String? = null,
    @Json(name = "backdrop_path") val backdropPath: String? = null,
    @Json(name = "release_date") val releaseDate: String? = null,
    @Json(name = "first_air_date") val firstAirDate: String? = null,
    @Json(name = "vote_average") val voteAverage: Double? = null,
    @Json(name = "original_language") val originalLanguage: String? = null,
    @Json(name = "genre_ids") val genreIds: List<Int> = emptyList(),
    val adult: Boolean? = false,
)

data class TmdbBelongsToCollectionDto(
    val id: Long,
    val name: String,
    @Json(name = "poster_path") val posterPath: String? = null,
    @Json(name = "backdrop_path") val backdropPath: String? = null,
)

data class TmdbCollectionDetailsDto(
    val id: Long,
    val name: String,
    val overview: String? = null,
    @Json(name = "poster_path") val posterPath: String? = null,
    @Json(name = "backdrop_path") val backdropPath: String? = null,
    val parts: List<TmdbMediaDto> = emptyList(),
)

data class TmdbSeasonSummaryDto(
    val id: Long = 0L,
    val name: String? = null,
    @Json(name = "season_number") val seasonNumber: Int = 0,
    @Json(name = "episode_count") val episodeCount: Int = 0,
    @Json(name = "air_date") val airDate: String? = null,
    @Json(name = "poster_path") val posterPath: String? = null,
    val overview: String? = null,
)

data class TmdbSeasonDetailsDto(
    val id: Long = 0L,
    val name: String? = null,
    @Json(name = "season_number") val seasonNumber: Int = 1,
    val overview: String? = null,
    val episodes: List<TmdbEpisodeDto> = emptyList(),
)

data class TmdbEpisodeDto(
    val id: Long = 0L,
    val name: String? = null,
    val overview: String? = null,
    @Json(name = "episode_number") val episodeNumber: Int = 1,
    @Json(name = "season_number") val seasonNumber: Int = 1,
    val runtime: Int? = null,
    @Json(name = "air_date") val airDate: String? = null,
    @Json(name = "still_path") val stillPath: String? = null,
    @Json(name = "vote_average") val voteAverage: Double? = null,
)

data class TmdbDetailsDto(
    val id: Long,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    @Json(name = "poster_path") val posterPath: String? = null,
    @Json(name = "backdrop_path") val backdropPath: String? = null,
    @Json(name = "release_date") val releaseDate: String? = null,
    @Json(name = "first_air_date") val firstAirDate: String? = null,
    @Json(name = "vote_average") val voteAverage: Double? = null,
    val runtime: Int? = null,
    @Json(name = "episode_run_time") val episodeRunTime: List<Int>? = null,
    @Json(name = "number_of_seasons") val numberOfSeasons: Int? = null,
    @Json(name = "number_of_episodes") val numberOfEpisodes: Int? = null,
    val seasons: List<TmdbSeasonSummaryDto> = emptyList(),
    @Json(name = "belongs_to_collection") val belongsToCollection: TmdbBelongsToCollectionDto? = null,
    val genres: List<TmdbGenreDto> = emptyList(),
    val credits: TmdbCreditsDto? = null,
    val similar: TmdbPagedResponse? = null,
    @Json(name = "imdb_id") val imdbId: String? = null,
    @Json(name = "external_ids") val externalIds: TmdbExternalIdsDto? = null,
    @Json(name = "watch/providers") val watchProviders: TmdbWatchProvidersResponseDto? = null,
    val videos: TmdbVideosResponseDto? = null,
    val images: TmdbImagesDto? = null,
    @Json(name = "release_dates") val releaseDates: TmdbReleaseDatesResponseDto? = null,
    @Json(name = "content_ratings") val contentRatings: TmdbContentRatingsResponseDto? = null,
)

data class TmdbImagesDto(
    val logos: List<TmdbImageAssetDto> = emptyList(),
)

data class TmdbImageAssetDto(
    @Json(name = "file_path") val filePath: String? = null,
    @Json(name = "iso_639_1") val iso6391: String? = null,
    @Json(name = "vote_average") val voteAverage: Double? = null,
    val width: Int? = null,
    val height: Int? = null,
)

data class TmdbReleaseDatesResponseDto(
    val results: List<TmdbReleaseDateCountryDto> = emptyList(),
)

data class TmdbReleaseDateCountryDto(
    @Json(name = "iso_3166_1") val iso31661: String? = null,
    @Json(name = "release_dates") val releaseDates: List<TmdbReleaseDateEntryDto> = emptyList(),
)

data class TmdbReleaseDateEntryDto(
    val certification: String? = null,
)

data class TmdbContentRatingsResponseDto(
    val results: List<TmdbContentRatingEntryDto> = emptyList(),
)

data class TmdbContentRatingEntryDto(
    @Json(name = "iso_3166_1") val iso31661: String? = null,
    val rating: String? = null,
)

data class TmdbVideosResponseDto(
    val results: List<TmdbVideoDto> = emptyList(),
)

data class TmdbVideoDto(
    val key: String? = null,
    val site: String? = null,
    val type: String? = null,
    val official: Boolean? = null,
)

data class TmdbExternalIdsDto(
    @Json(name = "imdb_id") val imdbId: String? = null,
)

data class TmdbGenreDto(
    val id: Int,
    val name: String,
)

data class TmdbCreditsDto(
    val cast: List<TmdbCastDto> = emptyList(),
)

data class TmdbCastDto(
    val id: Long,
    val name: String,
    val character: String? = null,
    @Json(name = "profile_path") val profilePath: String? = null,
)

data class TmdbWatchProvidersResponseDto(
    val results: Map<String, TmdbRegionProvidersDto> = emptyMap(),
)

data class TmdbRegionProvidersDto(
    val link: String? = null,
    val flatrate: List<TmdbProviderDto>? = null,
    val free: List<TmdbProviderDto>? = null,
    val ads: List<TmdbProviderDto>? = null,
    val rent: List<TmdbProviderDto>? = null,
    val buy: List<TmdbProviderDto>? = null,
)

data class TmdbProviderDto(
    @Json(name = "provider_id") val providerId: Int,
    @Json(name = "provider_name") val providerName: String,
    @Json(name = "logo_path") val logoPath: String? = null,
)
