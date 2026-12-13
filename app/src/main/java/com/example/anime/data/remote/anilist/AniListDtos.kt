package com.example.anime.data.remote.anilist

import com.squareup.moshi.Json

data class AniListGraphQlRequest(
    val query: String,
    val variables: Map<String, Any?>,
)

data class AniListGraphQlError(
    val message: String? = null,
    val status: Int? = null,
)

data class AniListPageGraphQlResponse(
    val data: AniListPageDataDto? = null,
    val errors: List<AniListGraphQlError>? = null,
)

data class AniListPageDataDto(
    @Json(name = "Page") val page: AniListPageDto? = null,
)

data class AniListPageDto(
    val media: List<AniListMediaDto> = emptyList(),
)

data class AniListDetailGraphQlResponse(
    val data: AniListDetailDataDto? = null,
    val errors: List<AniListGraphQlError>? = null,
)

data class AniListDetailDataDto(
    @Json(name = "Media") val media: AniListMediaDto? = null,
)

data class AniListTrailerDto(
    val id: String? = null,
    val site: String? = null,
)

data class AniListNextAiringEpisodeDto(
    val episode: Int? = null,
    val airingAt: Long? = null,
)

data class AniListRelationConnectionDto(
    val edges: List<AniListRelationEdgeDto> = emptyList(),
)

data class AniListRelationEdgeDto(
    val relationType: String? = null,
    val node: AniListRelatedMediaNodeDto? = null,
)

data class AniListRelatedMediaNodeDto(
    val id: Int,
    val title: AniListTitleDto? = null,
    val format: String? = null,
    val episodes: Int? = null,
    val seasonYear: Int? = null,
    val coverImage: AniListCoverImageDto? = null,
    val isAdult: Boolean? = false,
)

data class AniListRecommendationConnectionDto(
    val nodes: List<AniListRecommendationNodeDto> = emptyList(),
)

data class AniListRecommendationNodeDto(
    val mediaRecommendation: AniListRecommendedMediaDto? = null,
)

data class AniListRecommendedMediaDto(
    val id: Int,
    val title: AniListTitleDto? = null,
    val coverImage: AniListCoverImageDto? = null,
    val bannerImage: String? = null,
    val averageScore: Int? = null,
    val seasonYear: Int? = null,
    val episodes: Int? = null,
    val format: String? = null,
    val genres: List<String> = emptyList(),
    val isAdult: Boolean? = false,
)

data class AniListMediaDto(
    val id: Int,
    val idMal: Int? = null,
    val title: AniListTitleDto? = null,
    val coverImage: AniListCoverImageDto? = null,
    val bannerImage: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<AniListTagDto> = emptyList(),
    val averageScore: Int? = null,
    val episodes: Int? = null,
    val duration: Int? = null,
    val nextAiringEpisode: AniListNextAiringEpisodeDto? = null,
    val status: String? = null,
    val seasonYear: Int? = null,
    val format: String? = null,
    val isAdult: Boolean? = false,
    val trailer: AniListTrailerDto? = null,
    val studios: AniListStudioConnectionDto? = null,
    val externalLinks: List<AniListExternalLinkDto> = emptyList(),
    val relations: AniListRelationConnectionDto? = null,
    val recommendations: AniListRecommendationConnectionDto? = null,
)

data class AniListStudioConnectionDto(
    val nodes: List<AniListStudioNodeDto> = emptyList(),
)

data class AniListStudioNodeDto(
    val name: String? = null,
)

data class AniListExternalLinkDto(
    val id: Int? = null,
    val url: String? = null,
    val site: String? = null,
    val type: String? = null,
)

data class AniListTitleDto(
    val english: String? = null,
    val romaji: String? = null,
    val native: String? = null,
)

data class AniListCoverImageDto(
    val extraLarge: String? = null,
    val large: String? = null,
    val medium: String? = null,
)

data class AniListTagDto(
    val name: String,
    val isMediaSpoiler: Boolean? = false,
)

data class AniListAiringScheduleGraphQlResponse(
    val data: AniListAiringSchedulePageDataDto? = null,
    val errors: List<AniListGraphQlError>? = null,
)

data class AniListAiringSchedulePageDataDto(
    @Json(name = "Page") val page: AniListAiringSchedulePageDto? = null,
)

data class AniListAiringSchedulePageDto(
    val airingSchedules: List<AniListAiringScheduleItemDto> = emptyList(),
)

data class AniListAiringScheduleItemDto(
    val id: Int? = null,
    val episode: Int? = null,
    val airingAt: Long? = null,
    val media: AniListScheduleMediaDto? = null,
)

data class AniListScheduleMediaDto(
    val id: Int,
    val isAdult: Boolean? = false,
    val title: AniListTitleDto? = null,
    val coverImage: AniListCoverImageDto? = null,
)
