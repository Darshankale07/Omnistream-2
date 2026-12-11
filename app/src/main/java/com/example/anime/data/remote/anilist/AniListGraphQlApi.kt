package com.example.anime.data.remote.anilist

import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST

interface AniListGraphQlApi {
    @Headers(
        "Content-Type: application/json",
        "Accept: application/json",
    )
    @POST("/")
    suspend fun queryPage(
        @Body request: AniListGraphQlRequest,
    ): AniListPageGraphQlResponse

    @Headers(
        "Content-Type: application/json",
        "Accept: application/json",
    )
    @POST("/")
    suspend fun queryDetail(
        @Body request: AniListGraphQlRequest,
    ): AniListDetailGraphQlResponse

    @Headers(
        "Content-Type: application/json",
        "Accept: application/json",
    )
    @POST("/")
    suspend fun queryAiringSchedule(
        @Body request: AniListGraphQlRequest,
    ): AniListAiringScheduleGraphQlResponse
}
