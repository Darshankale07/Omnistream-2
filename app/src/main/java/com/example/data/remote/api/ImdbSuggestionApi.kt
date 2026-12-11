package com.example.data.remote.api

import com.example.data.remote.dto.ImdbSuggestionResponseDto
import retrofit2.http.GET
import retrofit2.http.Path

interface ImdbSuggestionApi {
    @GET("suggestion/{firstChar}/{slug}.json")
    suspend fun suggest(
        @Path("firstChar") firstChar: String,
        @Path("slug") slug: String,
    ): ImdbSuggestionResponseDto
}
