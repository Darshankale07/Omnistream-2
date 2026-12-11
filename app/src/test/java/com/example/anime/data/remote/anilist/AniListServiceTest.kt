package com.example.anime.data.remote.anilist

import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStatus
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class AniListServiceTest {

    private class FakeAniListApi(
        private val pageHandler: (AniListGraphQlRequest) -> AniListPageGraphQlResponse = {
            AniListPageGraphQlResponse()
        },
        private val detailHandler: (AniListGraphQlRequest) -> AniListDetailGraphQlResponse = {
            AniListDetailGraphQlResponse()
        },
        private val scheduleHandler: (AniListGraphQlRequest) -> AniListAiringScheduleGraphQlResponse = {
            AniListAiringScheduleGraphQlResponse()
        },
    ) : AniListGraphQlApi {
        var lastRequest: AniListGraphQlRequest? = null
            private set

        override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse {
            lastRequest = request
            return pageHandler(request)
        }

        override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse {
            lastRequest = request
            return detailHandler(request)
        }

        override suspend fun queryAiringSchedule(request: AniListGraphQlRequest): AniListAiringScheduleGraphQlResponse {
            lastRequest = request
            return scheduleHandler(request)
        }
    }

    @Test
    fun `fetchFeed enforces isAdult false, strips spoiler tags and html, and filters cleartext images`() = runTest {
        val fakeApi = FakeAniListApi(
            pageHandler = {
                AniListPageGraphQlResponse(
                    data = AniListPageDataDto(
                        page = AniListPageDto(
                            media = listOf(
                                AniListMediaDto(
                                    id = 154587,
                                    title = AniListTitleDto(
                                        english = "Frieren: Beyond Journey's End",
                                        romaji = "Sousou no Frieren",
                                    ),
                                    coverImage = AniListCoverImageDto(
                                        extraLarge = "https://s4.anilist.co/file/anilistcdn/media/anime/cover/frieren.jpg",
                                    ),
                                    bannerImage = "http://insecure.example/banner.jpg",
                                    description = "An elf mage reflects on <i>mortality</i>.<br>New journey begins.",
                                    genres = listOf("Adventure", "Drama", "Fantasy"),
                                    tags = listOf(
                                        AniListTagDto(name = "Magic", isMediaSpoiler = false),
                                        AniListTagDto(name = "Ending Twist", isMediaSpoiler = true),
                                    ),
                                    averageScore = 91,
                                    episodes = 28,
                                    status = "FINISHED",
                                    seasonYear = 2023,
                                    isAdult = false,
                                ),
                                AniListMediaDto(
                                    id = 999999,
                                    title = AniListTitleDto(romaji = "Blocked Adult Entry"),
                                    isAdult = true,
                                ),
                            ),
                        ),
                    ),
                )
            },
        )
        val service = AniListService(fakeApi)

        val result = service.fetchFeed(AnimeFeedSection.TOP_RATED)

        assertTrue(result is AnimeServiceResult.Success)
        val items = (result as AnimeServiceResult.Success).data
        assertEquals(1, items.size)
        val frieren = items.first()
        assertEquals(154587, frieren.anilistId)
        assertEquals("Frieren: Beyond Journey's End", frieren.title)
        assertEquals(listOf("Magic"), frieren.tags)
        assertNull("Non-HTTPS banner URL must be rejected", frieren.bannerImageUrl)
        assertFalse(frieren.synopsis.contains("<br>"))
        assertFalse(frieren.synopsis.contains("<i>"))
        assertEquals(false, fakeApi.lastRequest?.variables?.get("isAdult"))
    }

    @Test
    fun `searchAnime forwards query, genre, and status variables`() = runTest {
        val fakeApi = FakeAniListApi(
            pageHandler = {
                AniListPageGraphQlResponse(data = AniListPageDataDto(page = AniListPageDto(emptyList())))
            },
        )
        val service = AniListService(fakeApi)

        service.searchAnime(
            AnimeSearchFilter(
                query = "Dandadan",
                genre = "Action",
                status = AnimeStatus.RELEASING,
            ),
        )

        val vars = fakeApi.lastRequest!!.variables
        assertEquals("Dandadan", vars["search"])
        assertEquals("Action", vars["genre"])
        assertEquals("RELEASING", vars["status"])
        assertEquals(false, vars["isAdult"])
    }

    @Test
    fun `rate limited 429 response maps to RATE_LIMITED with Retry-After`() = runTest {
        val errorBody = "{}".toResponseBody("application/json".toMediaType())
        val rawResponse = okhttp3.Response.Builder()
            .code(429)
            .message("Too Many Requests")
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .headers(Headers.headersOf("Retry-After", "45"))
            .request(okhttp3.Request.Builder().url("https://graphql.anilist.co/").build())
            .build()
        val retrofitResponse = Response.error<AniListPageGraphQlResponse>(errorBody, rawResponse)

        val fakeApi = FakeAniListApi(
            pageHandler = { throw HttpException(retrofitResponse) },
        )
        val service = AniListService(fakeApi)

        val result = service.fetchFeed(AnimeFeedSection.TRENDING)

        assertEquals(
            AnimeServiceResult.Failure(AnimeErrorReason.RATE_LIMITED, retryAfterSeconds = 45),
            result,
        )
    }
}
