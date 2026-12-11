package com.example.data.remote.dto

data class TvMazeSearchResultDto(
    val score: Double? = null,
    val show: TvMazeShowDto? = null,
)

data class TvMazeScheduleEntryDto(
    val id: Long = 0L,
    val name: String? = null,
    val season: Int? = null,
    val number: Int? = null,
    val airdate: String? = null,
    val airtime: String? = null,
    val airstamp: String? = null,
    val runtime: Int? = null,
    val summary: String? = null,
    val image: TvMazeImageDto? = null,
    val show: TvMazeShowDto? = null,
)

data class TvMazeShowDto(
    val id: Long = 0L,
    val name: String? = null,
    val language: String? = null,
    val genres: List<String> = emptyList(),
    val status: String? = null,
    val runtime: Int? = null,
    val averageRuntime: Int? = null,
    val premiered: String? = null,
    val rating: TvMazeRatingDto? = null,
    val image: TvMazeImageDto? = null,
    val summary: String? = null,
    val _embedded: TvMazeEmbeddedDto? = null,
)

data class TvMazeRatingDto(
    val average: Double? = null,
)

data class TvMazeImageDto(
    val medium: String? = null,
    val original: String? = null,
)

data class TvMazeEmbeddedDto(
    val episodes: List<TvMazeEpisodeDto> = emptyList(),
    val cast: List<TvMazeCastEntryDto> = emptyList(),
)

data class TvMazeEpisodeDto(
    val id: Long = 0L,
    val name: String? = null,
    val season: Int = 1,
    val number: Int? = null,
    val airdate: String? = null,
    val runtime: Int? = null,
    val image: TvMazeImageDto? = null,
    val summary: String? = null,
)

data class TvMazeCastEntryDto(
    val person: TvMazePersonDto? = null,
    val character: TvMazeCharacterDto? = null,
)

data class TvMazePersonDto(
    val id: Long = 0L,
    val name: String? = null,
    val image: TvMazeImageDto? = null,
)

data class TvMazeCharacterDto(
    val name: String? = null,
)
