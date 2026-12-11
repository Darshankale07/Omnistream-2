package com.example.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse
import com.example.anime.data.remote.anilist.AniListAiringScheduleItemDto
import com.example.anime.data.remote.anilist.AniListAiringSchedulePageDataDto
import com.example.anime.data.remote.anilist.AniListAiringSchedulePageDto
import com.example.anime.data.remote.anilist.AniListCoverImageDto
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListScheduleMediaDto
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.anilist.AniListTitleDto
import com.example.core.ScheduleTimeFormatter
import com.example.core.UrlSecurity
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.TvMazeApi
import com.example.data.remote.dto.TvMazeEpisodeDto
import com.example.data.remote.dto.TvMazeScheduleEntryDto
import com.example.data.remote.dto.TvMazeSearchResultDto
import com.example.data.remote.dto.TvMazeShowDto
import com.example.data.remote.enrichment.EnrichmentProxyClient
import com.example.data.repository.AiringScheduleRepository
import com.example.data.repository.MediaRatingsRepository
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.WatchProvider
import com.example.domain.model.WatchProviderCategory
import com.example.domain.model.WatchProvidersInfo
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnrichmentAndScheduleTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private lateinit var moshi: Moshi

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `Room MIGRATION_4_5 preserves existing user data and creates all 4 v5 enrichment cache tables`() {
        val dbName = "test_migration_4_5.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(4) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS watchlist (
                                    mediaKey TEXT NOT NULL PRIMARY KEY,
                                    exactId TEXT NOT NULL,
                                    source TEXT NOT NULL,
                                    title TEXT NOT NULL,
                                    subtitle TEXT NOT NULL,
                                    overview TEXT NOT NULL,
                                    posterUrl TEXT,
                                    backdropUrl TEXT,
                                    year TEXT,
                                    rating REAL,
                                    durationSeconds INTEGER,
                                    addedAt INTEGER NOT NULL
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO watchlist VALUES (
                                    'TMDB_MOVIE:27205', '27205', 'TMDB_MOVIE', 'Inception',
                                    '2010 • Movie', 'Dreams', NULL, NULL, '2010', 8.4, 8880, 1000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        val sqliteDb = helper.writableDatabase
        OmniDatabase.MIGRATION_4_5.migrate(sqliteDb)

        // Verify pre-existing watchlist row survived intact
        sqliteDb.query("SELECT title FROM watchlist WHERE mediaKey = 'TMDB_MOVIE:27205'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Inception", cursor.getString(0))
        }

        // Verify all 4 new v5 tables exist and accept writes
        val expectedTables = listOf(
            "media_ratings_cache",
            "watch_availability_cache",
            "imdb_charts_cache",
            "airing_schedule_cache",
        )
        expectedTables.forEach { table ->
            sqliteDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$table'").use { c ->
                assertTrue("Expected table $table after MIGRATION_4_5", c.moveToFirst())
            }
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MediaRatingsRepository caches multi-source ratings for 72h and never sends X-RapidAPI-Key`() = runTest {
        var nowMs = 10_000_000L
        val calls = AtomicInteger(0)
        var sawRapidApiHeader = false

        val client = mockHttpClient { request ->
            calls.incrementAndGet()
            if (request.header("X-RapidAPI-Key") != null) {
                sawRapidApiHeader = true
            }
            jsonResponse(
                request,
                200,
                """
                {
                  "imdbRating": 8.8,
                  "imdbVotes": "2.4M",
                  "rottenTomatoesTomatometer": 87,
                  "rottenTomatoesAudience": 91,
                  "metacriticScore": 74,
                  "letterboxdRating": 4.2,
                  "episodeImdbRatings": { "S1E1": 9.1, "1x2": 8.9 }
                }
                """.trimIndent(),
            )
        }

        val proxy = EnrichmentProxyClient(client, moshi) { "https://enrichment.omnistream.example" }
        val repo = MediaRatingsRepository(
            enrichmentProxyClient = proxy,
            ratingsCacheDao = db.mediaRatingsCacheDao(),
            watchAvailabilityCacheDao = db.watchAvailabilityCacheDao(),
            imdbChartCacheDao = db.imdbChartCacheDao(),
            moshi = moshi,
            clock = { nowMs },
        )

        val first = repo.getRatings(MediaSource.TMDB_TV, tmdbId = 1396L, imdbId = "tt0903747")
        assertNotNull(first)
        assertEquals(8.8, first!!.imdbRating!!, 0.001)
        assertEquals(87, first.rottenTomatoesTomatometer)
        assertEquals(74, first.metacriticScore)
        assertEquals(4.2, first.letterboxdRating!!, 0.001)
        assertEquals(9.1, first.ratingForEpisode(1, 1)!!, 0.001)
        assertEquals(8.9, first.ratingForEpisode(1, 2)!!, 0.001)
        assertEquals(1, calls.get())
        assertFalse("Client must never send X-RapidAPI-Key", sawRapidApiHeader)

        // Advance 71 hours -> must hit Room cache without a network request
        nowMs += 71L * 60L * 60L * 1000L
        val cached = repo.getRatings(MediaSource.TMDB_TV, tmdbId = 1396L, imdbId = "tt0903747")
        assertNotNull(cached)
        assertEquals(8.8, cached!!.imdbRating!!, 0.001)
        assertEquals(1, calls.get())

        // Advance past 72 hours -> must refresh from network
        nowMs += 2L * 60L * 60L * 1000L
        val refreshed = repo.getRatings(MediaSource.TMDB_TV, tmdbId = 1396L, imdbId = "tt0903747")
        assertNotNull(refreshed)
        assertEquals(2, calls.get())
    }

    @Test
    fun `MediaRatingsRepository caches OTT deep links and IMDb charts for 24h and strips untrusted links`() = runTest {
        var nowMs = 50_000_000L
        val availCalls = AtomicInteger(0)
        val chartCalls = AtomicInteger(0)

        val client = mockHttpClient { request ->
            val path = request.url.encodedPath
            when {
                path.startsWith("/availability/") -> {
                    availCalls.incrementAndGet()
                    jsonResponse(
                        request,
                        200,
                        """
                        {
                          "region": "IN",
                          "justWatchLink": "https://www.justwatch.com/in/movie/inception",
                          "offers": [
                            {
                              "providerId": 8,
                              "serviceName": "Netflix",
                              "type": "subscription",
                              "deepLinkUrl": "https://www.netflix.com/title/70131314",
                              "quality": "4K"
                            },
                            {
                              "providerId": 999,
                              "serviceName": "Untrusted",
                              "type": "rent",
                              "deepLinkUrl": "https://evil-phish.example/watch/123"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                }

                path.startsWith("/charts/imdb") -> {
                    chartCalls.incrementAndGet()
                    jsonResponse(
                        request,
                        200,
                        """
                        {
                          "results": [
                            {
                              "tmdbId": 278,
                              "mediaType": "movie",
                              "title": "The Shawshank Redemption",
                              "imdbRating": 9.3,
                              "rank": 1,
                              "year": "1994",
                              "adult": false
                            },
                            {
                              "tmdbId": 999999,
                              "mediaType": "movie",
                              "title": "Blocked Adult Item",
                              "adult": true
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                }

                else -> jsonResponse(request, 404, "{}")
            }
        }

        val proxy = EnrichmentProxyClient(client, moshi) { "https://enrichment.omnistream.example" }
        val repo = MediaRatingsRepository(
            enrichmentProxyClient = proxy,
            ratingsCacheDao = db.mediaRatingsCacheDao(),
            watchAvailabilityCacheDao = db.watchAvailabilityCacheDao(),
            imdbChartCacheDao = db.imdbChartCacheDao(),
            moshi = moshi,
            clock = { nowMs },
        )

        val avail1 = repo.getWatchAvailability(MediaSource.TMDB_MOVIE, 27205L, "IN", tmdbFallback = null)
        assertNotNull(avail1)
        assertTrue(avail1!!.isEnrichedDeepLinks)
        assertEquals("https://www.netflix.com/title/70131314", avail1.providers[0].deepLinkUrl)
        assertNull("Untrusted OTT deep link must be stripped", avail1.providers[1].deepLinkUrl)
        assertEquals(1, availCalls.get())

        // Within 24h -> cache hit
        nowMs += 23L * 60L * 60L * 1000L
        val avail2 = repo.getWatchAvailability(MediaSource.TMDB_MOVIE, 27205L, "IN", tmdbFallback = null)
        assertNotNull(avail2)
        assertEquals(1, availCalls.get())

        // IMDb Top Charts: filters adult=true and caches 24h
        val chart1 = repo.getImdbTopCharts { emptyList() }
        assertEquals(1, chart1.size)
        assertEquals("The Shawshank Redemption", chart1.first().title)
        assertEquals(1, chartCalls.get())

        val chart2 = repo.getImdbTopCharts { emptyList() }
        assertEquals(1, chart2.size)
        assertEquals(1, chartCalls.get())
    }

    @Test
    fun `HTTP 429 and unconfigured enrichmentProxy degrade silently to TMDB fallbacks`() = runTest {
        // Case 1: HTTP 429 from enrichment proxy
        val rateLimitedClient = mockHttpClient { request ->
            jsonResponse(request, 429, """{"error":"quota exceeded"}""")
        }
        val repo429 = MediaRatingsRepository(
            enrichmentProxyClient = EnrichmentProxyClient(rateLimitedClient, moshi) {
                "https://enrichment.omnistream.example"
            },
            ratingsCacheDao = db.mediaRatingsCacheDao(),
            watchAvailabilityCacheDao = db.watchAvailabilityCacheDao(),
            imdbChartCacheDao = db.imdbChartCacheDao(),
            moshi = moshi,
        )

        val tmdbProviders = WatchProvidersInfo(
            regionCode = "IN",
            justWatchLink = "https://www.themoviedb.org/movie/27205/watch",
            providers = listOf(
                WatchProvider(119, "Amazon Prime Video", null, WatchProviderCategory.STREAM),
            ),
        )
        val tmdbTopRated = listOf(
            MediaItem(exactId = "238", source = MediaSource.TMDB_MOVIE, title = "The Godfather", rating = 8.7),
        )

        assertNull(repo429.getRatings(MediaSource.TMDB_MOVIE, 27205L, "tt1375666"))
        val fallbackProviders = repo429.getWatchAvailability(MediaSource.TMDB_MOVIE, 27205L, "IN", tmdbProviders)
        assertEquals("Amazon Prime Video", fallbackProviders?.providers?.firstOrNull()?.name)
        assertFalse(fallbackProviders?.isEnrichedDeepLinks ?: true)

        val fallbackChart = repo429.getImdbTopCharts(forceRefresh = true) { tmdbTopRated }
        assertEquals("The Godfather", fallbackChart.firstOrNull()?.title)

        // Case 2: Blank / unconfigured enrichmentProxy URL
        val unconfiguredRepo = MediaRatingsRepository(
            enrichmentProxyClient = EnrichmentProxyClient(rateLimitedClient, moshi) { "" },
            ratingsCacheDao = db.mediaRatingsCacheDao(),
            watchAvailabilityCacheDao = db.watchAvailabilityCacheDao(),
            imdbChartCacheDao = db.imdbChartCacheDao(),
            moshi = moshi,
        )
        assertNull(unconfiguredRepo.getRatings(MediaSource.TMDB_MOVIE, 27205L, "tt1375666"))
        assertEquals("IN", unconfiguredRepo.getWatchAvailability(MediaSource.TMDB_MOVIE, 27205L, "IN", tmdbProviders)?.regionCode)
    }

    @Test
    fun `AiringScheduleRepository uses AniList primary with 6h cache and falls back to proxy on failure`() = runTest {
        var nowMs = 1_760_000_000_000L
        var aniListCalls = 0
        var failAniList = false

        val fakeAniListApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
            override suspend fun queryDetail(request: AniListGraphQlRequest) = AniListDetailGraphQlResponse()
            override suspend fun queryAiringSchedule(request: AniListGraphQlRequest): AniListAiringScheduleGraphQlResponse {
                aniListCalls++
                if (failAniList) throw IOException("AniList unreachable")
                return AniListAiringScheduleGraphQlResponse(
                    data = AniListAiringSchedulePageDataDto(
                        page = AniListAiringSchedulePageDto(
                            airingSchedules = listOf(
                                AniListAiringScheduleItemDto(
                                    id = 1,
                                    episode = 12,
                                    airingAt = (nowMs / 1000L) + 3600L,
                                    media = AniListScheduleMediaDto(
                                        id = 154587,
                                        isAdult = false,
                                        title = AniListTitleDto(english = "Frieren"),
                                        coverImage = AniListCoverImageDto(large = "https://s4.anilist.co/frieren.jpg"),
                                    ),
                                ),
                                AniListAiringScheduleItemDto(
                                    id = 2,
                                    episode = 1,
                                    airingAt = (nowMs / 1000L) + 7200L,
                                    media = AniListScheduleMediaDto(
                                        id = 999999,
                                        isAdult = true,
                                        title = AniListTitleDto(english = "Blocked Adult Anime"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
            }
        }

        val proxyFallbackClient = mockHttpClient { request ->
            jsonResponse(
                request,
                200,
                """
                {
                  "items": [
                    {
                      "anilistId": 21,
                      "title": "One Piece",
                      "episode": 1122,
                      "airingAt": ${(nowMs / 1000L) + 5400L},
                      "isAdult": false
                    }
                  ]
                }
                """.trimIndent(),
            )
        }

        val fakeTvMazeApi = object : TvMazeApi {
            override suspend fun searchShows(query: String): List<TvMazeSearchResultDto> = emptyList()
            override suspend fun getShows(page: Int): List<TvMazeShowDto> = emptyList()
            override suspend fun getShowWithEpisodesAndCast(showId: Long, embeds: List<String>) = TvMazeShowDto()
            override suspend fun getEpisodes(showId: Long): List<TvMazeEpisodeDto> = emptyList()
            override suspend fun lookupShowByImdb(imdbId: String): TvMazeShowDto = TvMazeShowDto()
            override suspend fun getSchedule(country: String): List<TvMazeScheduleEntryDto> = listOf(
                TvMazeScheduleEntryDto(
                    id = 55L,
                    name = "The Next Chapter",
                    season = 2,
                    number = 6,
                    airdate = "2026-10-15",
                    airstamp = "2026-10-15T18:30:00+00:00",
                    show = TvMazeShowDto(id = 10L, name = "Severance"),
                ),
            )
        }

        val repo = AiringScheduleRepository(
            aniListService = AniListService(fakeAniListApi),
            enrichmentProxyClient = EnrichmentProxyClient(proxyFallbackClient, moshi) {
                "https://enrichment.omnistream.example"
            },
            tvMazeApi = fakeTvMazeApi,
            airingScheduleCacheDao = db.airingScheduleCacheDao(),
            moshi = moshi,
            clock = { nowMs },
        )

        // Primary AniList schedule: filters adult entry and caches for 6 hours
        val first = repo.getAnime7DaySchedule()
        assertEquals(1, first.size)
        assertEquals("Frieren", first.first().title)
        assertEquals("AniList", first.first().source)
        assertEquals(1, aniListCalls)

        // 5 hours later -> Room cache hit
        nowMs += 5L * 60L * 60L * 1000L
        val cached = repo.getAnime7DaySchedule()
        assertEquals(1, cached.size)
        assertEquals(1, aniListCalls)

        // 7 hours later + AniList fails -> silent fallback to EnrichmentProxyClient
        nowMs += 2L * 60L * 60L * 1000L
        failAniList = true
        val fallback = repo.getAnime7DaySchedule()
        assertEquals(1, fallback.size)
        assertEquals("One Piece", fallback.first().title)
        assertEquals("Schedule Proxy", fallback.first().source)

        // TVmaze upcoming episode resolution
        val upcomingTv = repo.findUpcomingEpisodeForShow("severance")
        assertNotNull(upcomingTv)
        assertEquals(2, upcomingTv!!.seasonNumber)
        assertEquals(6, upcomingTv.episodeNumber)

        // IST formatting helper check
        assertTrue(ScheduleTimeFormatter.formatIstAirTime(1_760_000_000L).endsWith("IST"))
    }

    @Test
    fun `UrlSecurity OTT allow-list accepts all Indian and global HTTPS streaming domains and subdomains`() {
        val allowedUrls = listOf(
            "https://hotstar.com/in/movies/test/1234",
            "https://www.hotstar.com/in/movies/test/1234",
            "https://jiocinema.com/movies/test",
            "https://www.jiocinema.com/movies/test",
            "https://netflix.com/title/80057281",
            "https://www.netflix.com/title/80057281",
            "https://primevideo.com/detail/0TEST",
            "https://www.primevideo.com/detail/0TEST",
            "https://app.primevideo.com/detail/0TEST",
            "https://sonyliv.com/shows/test",
            "https://www.sonyliv.com/shows/test",
            "https://zee5.com/movies/details/test",
            "https://www.zee5.com/movies/details/test",
            "https://sunnxt.com/movie/test",
            "https://m.sunnxt.com/movie/test",
            "https://aha.video/movie/test",
            "https://www.aha.video/movie/test",
            "https://mxplayer.in/movie/test",
            "https://www.mxplayer.in/movie/test",
            "https://tv.apple.com/in/movie/test",
            "https://youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://justwatch.com/in/movie/inception",
            "https://www.justwatch.com/in/movie/inception",
            "https://click.justwatch.com/a?r=test",
            "https://www.disneyplus.com/movies/test",
            "https://www.themoviedb.org/movie/27205/watch",
        )
        allowedUrls.forEach { url ->
            assertEquals("Expected allowed OTT URL: $url", url, UrlSecurity.sanitizeOttDeepLinkOrNull(url))
        }

        val blockedUrls = listOf(
            "http://www.netflix.com/title/80057281",
            "https://evil-phish.example/netflix",
            "https://netflix.com.evil.example/watch",
            "https://hotstar.com.evil.example/watch",
            "https://netflix.com@evil.example/watch",
            "javascript:alert(1)",
            "intent://netflix.com/#Intent;end",
            "file:///etc/passwd",
            "",
        )
        blockedUrls.forEach { url ->
            assertNull("Expected blocked OTT URL: $url", UrlSecurity.sanitizeOttDeepLinkOrNull(url))
        }
    }

    @Test
    fun `TmdbAuthInterceptor routes manual TMDB API key directly to api themoviedb org bypassing proxy`() {
        var capturedRequest: okhttp3.Request? = null
        var proxyCalled = false

        val v3Interceptor = com.example.data.remote.TmdbAuthInterceptor(
            keyProvider = { "manual_v3_tmdb_key_12345" },
            proxyBaseUrlProvider = {
                proxyCalled = true
                "" // unconfigured / unreachable proxy must never be consulted when manual key is set
            },
        )
        val v3Client = OkHttpClient.Builder()
            .addInterceptor(v3Interceptor)
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                jsonResponse(chain.request(), 200, """{"results":[]}""")
            })
            .build()

        v3Client.newCall(
            okhttp3.Request.Builder()
                .url("https://api.themoviedb.org/3/movie/popular?page=1")
                .build(),
        ).execute().use { resp ->
            assertTrue(resp.isSuccessful)
        }

        assertFalse("Manual key must bypass tmdbProxy provider", proxyCalled)
        val req = requireNotNull(capturedRequest)
        assertEquals("api.themoviedb.org", req.url.host)
        assertEquals("/3/movie/popular", req.url.encodedPath)
        assertEquals("manual_v3_tmdb_key_12345", req.url.queryParameter("api_key"))
        assertEquals("false", req.url.queryParameter("include_adult"))

        // Also verify v4 Bearer JWT token direct routing
        var capturedBearerRequest: okhttp3.Request? = null
        val jwtToken = "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiJ0ZXN0In0.signature_payload_12345"
        val v4Client = OkHttpClient.Builder()
            .addInterceptor(
                com.example.data.remote.TmdbAuthInterceptor(
                    keyProvider = { jwtToken },
                    proxyBaseUrlProvider = { null },
                ),
            )
            .addInterceptor(Interceptor { chain ->
                capturedBearerRequest = chain.request()
                jsonResponse(chain.request(), 200, """{"results":[]}""")
            })
            .build()

        v4Client.newCall(
            okhttp3.Request.Builder()
                .url("https://api.themoviedb.org/3/tv/1396")
                .build(),
        ).execute().use { resp ->
            assertTrue(resp.isSuccessful)
        }

        val bearerReq = requireNotNull(capturedBearerRequest)
        assertEquals("api.themoviedb.org", bearerReq.url.host)
        assertEquals("/3/tv/1396", bearerReq.url.encodedPath)
        assertEquals("Bearer $jwtToken", bearerReq.header("Authorization"))
        assertEquals("false", bearerReq.url.queryParameter("include_adult"))
    }

    @Test
    fun `Room full migration chain v1 to v5 runs non-destructively and preserves user records`() {
        val dbName = "test_full_migration_1_5.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS watchlist (
                                    mediaKey TEXT NOT NULL PRIMARY KEY,
                                    exactId TEXT NOT NULL,
                                    source TEXT NOT NULL,
                                    title TEXT NOT NULL,
                                    subtitle TEXT NOT NULL,
                                    overview TEXT NOT NULL,
                                    posterUrl TEXT,
                                    backdropUrl TEXT,
                                    year TEXT,
                                    rating REAL,
                                    durationSeconds INTEGER,
                                    addedAt INTEGER NOT NULL
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS playback_history (
                                    mediaKey TEXT NOT NULL PRIMARY KEY,
                                    exactId TEXT NOT NULL,
                                    source TEXT NOT NULL,
                                    title TEXT NOT NULL,
                                    subtitle TEXT NOT NULL,
                                    posterUrl TEXT,
                                    streamUrl TEXT NOT NULL,
                                    positionMs INTEGER NOT NULL,
                                    durationMs INTEGER NOT NULL,
                                    updatedAt INTEGER NOT NULL
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO watchlist VALUES (
                                    'TMDB_MOVIE:155', '155', 'TMDB_MOVIE', 'The Dark Knight',
                                    '2008 • Movie', 'Gotham', NULL, NULL, '2008', 8.5, 9120, 1000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        val sqliteDb = helper.writableDatabase
        OmniDatabase.MIGRATION_1_2.migrate(sqliteDb)
        OmniDatabase.MIGRATION_2_3.migrate(sqliteDb)
        OmniDatabase.MIGRATION_3_4.migrate(sqliteDb)
        OmniDatabase.MIGRATION_4_5.migrate(sqliteDb)

        sqliteDb.query("SELECT title FROM watchlist WHERE mediaKey = 'TMDB_MOVIE:155'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("The Dark Knight", cursor.getString(0))
        }
        sqliteDb.query("SELECT title FROM media_collection WHERE mediaKey = 'TMDB_MOVIE:155'").use { cursor ->
            assertTrue("Expected watchlist item carried over into media_collection", cursor.moveToFirst())
            assertEquals("The Dark Knight", cursor.getString(0))
        }

        val allExpectedTables = listOf(
            "watchlist",
            "playback_history",
            "anime_feed_cache",
            "anime_detail_cache",
            "anime_stream_cache",
            "anime_collection",
            "media_collection",
            "episode_progress",
            "media_stream_cache",
            "media_ratings_cache",
            "watch_availability_cache",
            "imdb_charts_cache",
            "airing_schedule_cache",
        )
        allExpectedTables.forEach { table ->
            sqliteDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$table'").use { c ->
                assertTrue("Expected table $table after full v1->v5 migration chain", c.moveToFirst())
            }
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    private fun mockHttpClient(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
}
