package com.example.data.remote.dto

import com.squareup.moshi.Json

data class ImdbSuggestionImageDto(
    val imageUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)

data class ImdbSuggestionItemDto(
    val id: String? = null,
    @Json(name = "l") val title: String? = null,
    @Json(name = "q") val typeLabel: String? = null,
    @Json(name = "qid") val qid: String? = null,
    @Json(name = "y") val year: Int? = null,
    @Json(name = "yr") val yearRange: String? = null,
    @Json(name = "s") val stars: String? = null,
    @Json(name = "i") val image: ImdbSuggestionImageDto? = null,
)

data class ImdbSuggestionResponseDto(
    @Json(name = "d") val items: List<ImdbSuggestionItemDto>? = null,
    @Json(name = "q") val query: String? = null,
)
