package com.example.anime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.local.entity.AnimeDetailCacheEntity
import com.example.anime.data.remote.anilist.AniListAiringScheduleGraphQlResponse
import com.example.anime.data.remote.anilist.AniListAiringScheduleItemDto
import com.example.anime.data.remote.anilist.AniListAiringSchedulePageDataDto
import com.example.anime.data.remote.anilist.AniListAiringSchedulePageDto
import com.example.anime.data.remote.anilist.AniListCoverImageDto
import com.example.anime.data.remote.anilist.AniListDetailDataDto
import com.example.anime.data.remote.anilist.AniListDetailGraphQlResponse
import com.example.anime.data.remote.anilist.AniListExternalLinkDto
import com.example.anime.data.remote.anilist.AniListGraphQlApi
import com.example.anime.data.remote.anilist.AniListGraphQlRequest
import com.example.anime.data.remote.anilist.AniListMediaDto
import com.example.anime.data.remote.anilist.AniListPageDataDto
import com.example.anime.data.remote.anilist.AniListPageDto
import com.example.anime.data.remote.anilist.AniListPageGraphQlResponse
import com.example.anime.data.remote.anilist.AniListScheduleMediaDto
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.anilist.AniListStudioConnectionDto
import com.example.anime.data.remote.anilist.AniListStudioNodeDto
import com.example.anime.data.remote.anilist.AniListTitleDto
import com.example.anime.data.remote.anilist.AniListTrailerDto
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.repository.AnimeRepository
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStatus
import com.example.anime.domain.model.AnimeStreamingLink
import com.example.core.UrlSecurity
import com.example.data.local.OmniDatabase
import com.example.data.remote.enrichment.EnrichmentProxyClient
import com.example.data.repository.AiringScheduleRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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
import retrofit2.HttpException
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AniListSectionUpgradeTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun rateLimitException(retryAfterSec: Int): HttpException {
        val raw = okhttp3.Response.Builder()
            .code(429)
            .message("Too Many Requests")
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .request(okhttp3.Request.Builder().url("https://graphql.anilist.co/").build())
            .headers(Headers.headersOf("Retry-After", retryAfterSec.toString()))
            .build()
        val body = "rate limited".toResponseBody("application/json".toMediaType())
        return HttpException(Response.error<Any>(body, raw))
    }

    private fun buildRepo(
        api: AniListGraphQlApi,
        clock: () -> Long,
    ): AnimeRepository {
        val service = AniListService(api = api, clock = clock)
        val coordinator = FallbackAnimeStreamCoordinator(
            providers = emptyList(),
            streamCacheDao = db.animeStreamCacheDao(),
            moshi = moshi,
        )
        return AnimeRepository(
            aniListService = service,
            streamCoordinator = coordinator,
            metadataCacheDao = db.animeMetadataCacheDao(),
            collectionDao = db.animeCollectionDao(),
            clock = clock,
        )
    }

    @Test
    fun `isAdult filtering, Popular This Season query, spoiler stripping, studio and trailer extraction`() = runTest {
        val capturedVars = mutableListOf<Map<String, Any?>>()
        val api = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse {
                capturedVars.add(request.variables)
                return AniListPageGraphQlResponse(
                    data = AniListPageDataDto(
                        page = AniListPageDto(
                            media = listOf(
                                AniListMediaDto(
                                    id = 154587,
                                    title = AniListTitleDto(english = "Frieren: Beyond Journey's End"),
                                    coverImage = AniListCoverImageDto(large = "https://s4.anilist.co/frieren.jpg"),
                                    bannerImage = "http://insecure.anilist.co/banner.jpg",
                                    description = "An <i>elven</i> mage reflects.<br>~!Hidden major spoiler!~ <span class=\"spoiler\">Another spoiler</span> &amp; adventures.",
                                    genres = listOf("Adventure", "Drama", "Fantasy"),
                                    averageScore = 91,
                                    episodes = 28,
                                    status = "FINISHED",
                                    seasonYear = 2023,
                                    isAdult = false,
                                    trailer = AniListTrailerDto(id = "Iwr1aLEDpe4", site = "youtube"),
                                    studios = AniListStudioConnectionDto(
                                        nodes = listOf(AniListStudioNodeDto(name = "MADHOUSE")),
                                    ),
                                ),
                                AniListMediaDto(
                                    id = 999999,
                                    title = AniListTitleDto(english = "Blocked Adult Entry"),
                                    isAdult = true,
                                ),
                            ),
                        ),
                    ),
                )
            }

            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse {
                capturedVars.add(request.variables)
                return AniListDetailGraphQlResponse(
                    data = AniListDetailDataDto(
                        media = AniListMediaDto(
                            id = 999999,
                            title = AniListTitleDto(english = "Blocked Adult Detail"),
                            isAdult = true,
                        ),
                    ),
                )
            }

            override suspend fun queryAiringSchedule(request: AniListGraphQlRequest): AniListAiringScheduleGraphQlResponse {
                return AniListAiringScheduleGraphQlResponse(
                    data = AniListAiringSchedulePageDataDto(
                        page = AniListAiringSchedulePageDto(
                            airingSchedules = listOf(
                                AniListAiringScheduleItemDto(
                                    id = 1,
                                    episode = 5,
                                    airingAt = 1_730_000_000L,
                                    media = AniListScheduleMediaDto(
                                        id = 101,
                                        isAdult = false,
                                        title = AniListTitleDto(english = "Safe Show"),
                                    ),
                                ),
                                AniListAiringScheduleItemDto(
                                    id = 2,
                                    episode = 1,
                                    airingAt = 1_730_003_600L,
                                    media = AniListScheduleMediaDto(
                                        id = 202,
                                        isAdult = true,
                                        title = AniListTitleDto(english = "Adult Show"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
            }
        }

        // Fixed UTC timestamp in April 2026 -> SPRING 2026
        val service = AniListService(api = api, clock = { 1_776_000_000_000L })

        val seasonResult = service.fetchFeed(AnimeFeedSection.POPULAR_THIS_SEASON)
        assertTrue(seasonResult is AnimeServiceResult.Success)
        val items = (seasonResult as AnimeServiceResult.Success).data
        assertEquals(1, items.size)
        val frieren = items.first()
        assertEquals(154587, frieren.anilistId)
        assertEquals("MADHOUSE", frieren.studio)
        assertEquals("Iwr1aLEDpe4", frieren.trailerYoutubeId)
        assertEquals("youtube", frieren.trailerSite)
        assertNull(frieren.bannerImageUrl) // http:// rejected
        assertFalse(frieren.synopsis.contains("Hidden major spoiler"))
        assertFalse(frieren.synopsis.contains("Another spoiler"))
        assertFalse(frieren.synopsis.contains("<i>"))
        assertTrue(frieren.synopsis.contains("elven"))
        assertTrue(frieren.synopsis.contains("& adventures."))

        // Verify query variables enforced isAdult = false and season/seasonYear
        assertEquals(false, capturedVars.first()["isAdult"])
        assertEquals("SPRING", capturedVars.first()["season"])
        assertEquals(2026, capturedVars.first()["seasonYear"])

        // Search also passes isAdult = false
        service.searchAnime(AnimeSearchFilter(query = "Frieren", genre = "Fantasy", status = AnimeStatus.FINISHED))
        assertEquals(false, capturedVars[1]["isAdult"])

        // Detail rejects isAdult = true response as NOT_FOUND
        val adultDetail = service.fetchAnimeDetails(999999)
        assertTrue(adultDetail is AnimeServiceResult.Failure)
        assertEquals(AnimeErrorReason.NOT_FOUND, (adultDetail as AnimeServiceResult.Failure).reason)

        // Airing schedule filters out isAdult = true entries
        val sched = service.fetchAiringSchedule(1_729_900_000L, 1_730_500_000L)
        assertTrue(sched is AnimeServiceResult.Success)
        val entries = (sched as AnimeServiceResult.Success).data
        assertEquals(1, entries.size)
        assertEquals(101, entries.first().anilistId)
    }

    @Test
    fun `streaming links strictly allow STREAMING https allow-listed hosts and block dangerous schemes`() = runTest {
        val api = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
            override suspend fun queryAiringSchedule(request: AniListGraphQlRequest) = AniListAiringScheduleGraphQlResponse()
            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse {
                return AniListDetailGraphQlResponse(
                    data = AniListDetailDataDto(
                        media = AniListMediaDto(
                            id = 500,
                            title = AniListTitleDto(english = "Link Security Show"),
                            isAdult = false,
                            externalLinks = listOf(
                                AniListExternalLinkDto(1, "https://www.crunchyroll.com/series/abc", "Crunchyroll", "STREAMING"),
                                AniListExternalLinkDto(2, "https://www.netflix.com/title/12345", "Netflix", "STREAMING"),
                                AniListExternalLinkDto(3, "https://www.hidive.com/tv/show", "HIDIVE", "STREAMING"),
                                // Non-STREAMING type must be ignored even on allow-listed domain
                                AniListExternalLinkDto(4, "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "YouTube", "INFO"),
                                // Dangerous schemes & non-HTTPS must be blocked
                                AniListExternalLinkDto(5, "javascript:alert(1)", "EvilJS", "STREAMING"),
                                AniListExternalLinkDto(6, "file:///etc/passwd", "EvilFile", "STREAMING"),
                                AniListExternalLinkDto(7, "data:text/html,<script>alert(1)</script>", "EvilData", "STREAMING"),
                                AniListExternalLinkDto(8, "intent://scan/#Intent;scheme=zxing;end", "EvilIntent", "STREAMING"),
                                AniListExternalLinkDto(9, "http://www.crunchyroll.com/insecure", "InsecureCR", "STREAMING"),
                                // Unlisted host & userInfo spoofing must be blocked
                                AniListExternalLinkDto(10, "https://untrusted-pirate-site.xyz/watch", "Unknown", "STREAMING"),
                                AniListExternalLinkDto(11, "https://evil@www.netflix.com/phish", "UserInfoSpoof", "STREAMING"),
                            ),
                        ),
                    ),
                )
            }
        }

        val service = AniListService(api)
        val result = service.fetchAnimeDetails(500)
        assertTrue(result is AnimeServiceResult.Success)
        val links = (result as AnimeServiceResult.Success).data.streamingLinks
        assertEquals(3, links.size)
        assertEquals(listOf("Crunchyroll", "Netflix", "HIDIVE"), links.map { it.site })

        // Direct UrlSecurity checks
        assertFalse(UrlSecurity.isAllowedAnimeStreamingUrl("javascript:alert(1)"))
        assertFalse(UrlSecurity.isAllowedAnimeStreamingUrl("file:///sdcard/x"))
        assertFalse(UrlSecurity.isAllowedAnimeStreamingUrl("data:text/html,hi"))
        assertFalse(UrlSecurity.isAllowedAnimeStreamingUrl("intent://foo#Intent;end"))
        assertFalse(UrlSecurity.isAllowedAnimeStreamingUrl("http://netflix.com/title/1"))
        assertFalse(UrlSecurity.isAllowedAnimeStreamingUrl("https://evil.example.com/watch"))
        assertTrue(UrlSecurity.isAllowedAnimeStreamingUrl("https://www.crunchyroll.com/watch/1"))
    }

    @Test
    fun `HTTP 429 honors Retry-After cooldown and returns cached feed, detail, and schedule with notice`() = runTest {
        var nowMs = 1_750_000_000_000L
        var return429 = false
        var pageCalls = 0
        var detailCalls = 0
        var scheduleCalls = 0

        val api = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest): AniListPageGraphQlResponse {
                pageCalls++
                if (return429) throw rateLimitException(retryAfterSec = 45)
                return AniListPageGraphQlResponse(
                    data = AniListPageDataDto(
                        page = AniListPageDto(
                            media = listOf(
                                AniListMediaDto(
                                    id = 10,
                                    title = AniListTitleDto(english = "Cached Trending Anime"),
                                    isAdult = false,
                                ),
                            ),
                        ),
                    ),
                )
            }

            override suspend fun queryDetail(request: AniListGraphQlRequest): AniListDetailGraphQlResponse {
                detailCalls++
                if (return429) throw rateLimitException(retryAfterSec = 45)
                return AniListDetailGraphQlResponse(
                    data = AniListDetailDataDto(
                        media = AniListMediaDto(
                            id = 10,
                            title = AniListTitleDto(english = "Cached Detail Anime"),
                            studios = AniListStudioConnectionDto(listOf(AniListStudioNodeDto("MAPPA"))),
                            externalLinks = listOf(
                                AniListExternalLinkDto(1, "https://www.netflix.com/title/10", "Netflix", "STREAMING"),
                            ),
                            isAdult = false,
                        ),
                    ),
                )
            }

            override suspend fun queryAiringSchedule(request: AniListGraphQlRequest): AniListAiringScheduleGraphQlResponse {
                scheduleCalls++
                if (return429) throw rateLimitException(retryAfterSec = 45)
                return AniListAiringScheduleGraphQlResponse(
                    data = AniListAiringSchedulePageDataDto(
                        page = AniListAiringSchedulePageDto(
                            airingSchedules = listOf(
                                AniListAiringScheduleItemDto(
                                    id = 1,
                                    episode = 3,
                                    airingAt = (nowMs / 1000L) + 3600L,
                                    media = AniListScheduleMediaDto(
                                        id = 10,
                                        isAdult = false,
                                        title = AniListTitleDto(english = "Cached Schedule Anime"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
            }
        }

        val service = AniListService(api = api, clock = { nowMs })
        val coordinator = FallbackAnimeStreamCoordinator(
            providers = emptyList(),
            streamCacheDao = db.animeStreamCacheDao(),
            moshi = moshi,
        )
        val animeRepo = AnimeRepository(
            aniListService = service,
            streamCoordinator = coordinator,
            metadataCacheDao = db.animeMetadataCacheDao(),
            collectionDao = db.animeCollectionDao(),
            clock = { nowMs },
        )
        val scheduleRepo = AiringScheduleRepository(
            aniListService = service,
            enrichmentProxyClient = EnrichmentProxyClient(OkHttpClient(), moshi, baseUrlProvider = { null }),
            tvMazeApi = null,
            airingScheduleCacheDao = db.airingScheduleCacheDao(),
            moshi = moshi,
            clock = { nowMs },
        )

        // 1. Prime Room caches
        assertTrue(animeRepo.loadFeed(AnimeFeedSection.TRENDING) is AnimeServiceResult.Success)
        assertTrue(animeRepo.getAnimeDetails(10) is AnimeServiceResult.Success)
        assertTrue(scheduleRepo.getAnime7DayScheduleResult() is AnimeServiceResult.Success)
        assertEquals(1, pageCalls)
        assertEquals(1, detailCalls)
        assertEquals(1, scheduleCalls)

        // 2. Within 6h TTL, served from cache without hitting AniList
        nowMs += 2L * 60L * 60L * 1000L
        val cachedFeed = animeRepo.loadFeed(AnimeFeedSection.TRENDING) as AnimeServiceResult.Success
        assertTrue(cachedFeed.fromCache)
        assertNull(cachedFeed.rateLimitedRetryAfterSeconds)
        assertEquals(1, pageCalls)

        val cachedDetail = animeRepo.getAnimeDetails(10) as AnimeServiceResult.Success
        assertTrue(cachedDetail.fromCache)
        assertEquals("MAPPA", cachedDetail.data.studio)
        assertEquals(1, cachedDetail.data.streamingLinks.size)
        assertEquals(1, detailCalls)

        val cachedSched = scheduleRepo.getAnime7DayScheduleResult() as AnimeServiceResult.Success
        assertTrue(cachedSched.fromCache)
        assertEquals(1, scheduleCalls)

        // 3. Advance past 6h TTL and simulate HTTP 429 Retry-After: 45
        nowMs += 5L * 60L * 60L * 1000L
        return429 = true

        val feedOn429 = animeRepo.loadFeed(AnimeFeedSection.TRENDING) as AnimeServiceResult.Success
        assertTrue(feedOn429.fromCache)
        assertEquals(45, feedOn429.rateLimitedRetryAfterSeconds)
        assertEquals(2, pageCalls)

        // While within the 45s Retry-After cooldown, detail and schedule do NOT hammer AniList
        // and immediately return cached data with the remaining cooldown seconds!
        val detailDuringCooldown = animeRepo.getAnimeDetails(10) as AnimeServiceResult.Success
        assertTrue(detailDuringCooldown.fromCache)
        assertEquals(45, detailDuringCooldown.rateLimitedRetryAfterSeconds)
        assertEquals(1, detailCalls) // Did not spam AniList during cooldown!

        val schedDuringCooldown = scheduleRepo.getAnime7DayScheduleResult() as AnimeServiceResult.Success
        assertTrue(schedDuringCooldown.fromCache)
        assertEquals(45, schedDuringCooldown.rateLimitedRetryAfterSeconds)
        assertEquals(1, scheduleCalls) // Did not spam AniList during cooldown!

        // 4. Advance past 45s cooldown and recover
        nowMs += 50_000L
        return429 = false
        val recoveredFeed = animeRepo.loadFeed(AnimeFeedSection.TRENDING) as AnimeServiceResult.Success
        assertFalse(recoveredFeed.fromCache)
        assertNull(recoveredFeed.rateLimitedRetryAfterSeconds)
        assertEquals(3, pageCalls)
    }

    @Test
    fun `collection tracking supports all statuses and +1 episode watched persists and auto-completes`() = runTest {
        val dummyApi = object : AniListGraphQlApi {
            override suspend fun queryPage(request: AniListGraphQlRequest) = AniListPageGraphQlResponse()
            override suspend fun queryDetail(request: AniListGraphQlRequest) = AniListDetailGraphQlResponse()
            override suspend fun queryAiringSchedule(request: AniListGraphQlRequest) = AniListAiringScheduleGraphQlResponse()
        }
        val repo = buildRepo(dummyApi) { 1_750_000_000_000L }

        val anime = AnimeItem(
            anilistId = 2026,
            title = "Bocchi the Rock!",
            coverImageUrl = "https://s4.anilist.co/bocchi.jpg",
            episodeCount = 3,
        )

        // Add to Plan to Watch
        repo.saveToCollection(anime, AnimeCollectionStatus.PLAN_TO_WATCH)
        var entry = repo.observeCollectionEntry(2026).first()
        assertNotNull(entry)
        assertEquals(AnimeCollectionStatus.PLAN_TO_WATCH, entry!!.status)
        assertEquals(0, entry.lastWatchedEpisodeNumber)

        // +1 episode watched -> ep 1, auto-switches to Watching
        val ep1 = repo.incrementEpisodeWatched(anime)
        assertEquals(1, ep1.lastWatchedEpisodeNumber)
        assertEquals(AnimeCollectionStatus.WATCHING, ep1.status)

        // +1 -> ep 2, stays Watching
        val ep2 = repo.incrementEpisodeWatched(anime)
        assertEquals(2, ep2.lastWatchedEpisodeNumber)
        assertEquals(AnimeCollectionStatus.WATCHING, ep2.status)

        // +1 -> ep 3 (final episode), auto-promotes to Completed
        val ep3 = repo.incrementEpisodeWatched(anime)
        assertEquals(3, ep3.lastWatchedEpisodeNumber)
        assertEquals(AnimeCollectionStatus.COMPLETED, ep3.status)

        // +1 again clamps at totalEpisodes = 3
        val epClamped = repo.incrementEpisodeWatched(anime)
        assertEquals(3, epClamped.lastWatchedEpisodeNumber)
        assertEquals(AnimeCollectionStatus.COMPLETED, epClamped.status)

        // Explicit Dropped status preserves lastWatchedEpisodeNumber = 3
        repo.saveToCollection(anime, AnimeCollectionStatus.DROPPED)
        entry = repo.observeCollectionEntry(2026).first()
        assertEquals(AnimeCollectionStatus.DROPPED, entry!!.status)
        assertEquals(3, entry.lastWatchedEpisodeNumber)
    }

    @Test
    fun `Room non-destructive MIGRATION_8_9 preserves existing anime_detail_cache rows and adds new columns`() = runTest {
        val dbName = "migration_8_9_test.db"
        context.deleteDatabase(dbName)

        // Create a real SQLite v8 database using exact v1 core tables + MIGRATION_1_2 .. MIGRATION_7_8
        val supportHelper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `cached_catalog` (
                                    `section` TEXT NOT NULL,
                                    `mediaKey` TEXT NOT NULL,
                                    `exactId` TEXT NOT NULL,
                                    `source` TEXT NOT NULL,
                                    `title` TEXT NOT NULL,
                                    `subtitle` TEXT NOT NULL,
                                    `overview` TEXT NOT NULL,
                                    `posterUrl` TEXT,
                                    `backdropUrl` TEXT,
                                    `year` TEXT,
                                    `rating` REAL,
                                    `durationSeconds` INTEGER,
                                    `sortOrder` INTEGER NOT NULL,
                                    `cachedAt` INTEGER NOT NULL,
                                    PRIMARY KEY(`section`, `mediaKey`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_cached_catalog_section_sortOrder` ON `cached_catalog` (`section`, `sortOrder`)",
                            )
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `watchlist` (
                                    `mediaKey` TEXT NOT NULL,
                                    `exactId` TEXT NOT NULL,
                                    `source` TEXT NOT NULL,
                                    `title` TEXT NOT NULL,
                                    `subtitle` TEXT NOT NULL,
                                    `overview` TEXT NOT NULL,
                                    `posterUrl` TEXT,
                                    `backdropUrl` TEXT,
                                    `year` TEXT,
                                    `rating` REAL,
                                    `durationSeconds` INTEGER,
                                    `addedAt` INTEGER NOT NULL,
                                    PRIMARY KEY(`mediaKey`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `playback_history` (
                                    `mediaKey` TEXT NOT NULL,
                                    `exactId` TEXT NOT NULL,
                                    `source` TEXT NOT NULL,
                                    `title` TEXT NOT NULL,
                                    `subtitle` TEXT NOT NULL,
                                    `posterUrl` TEXT,
                                    `backdropUrl` TEXT,
                                    `positionMs` INTEGER NOT NULL,
                                    `durationMs` INTEGER NOT NULL,
                                    `isLive` INTEGER NOT NULL,
                                    `completed` INTEGER NOT NULL,
                                    `lastWatchedAt` INTEGER NOT NULL,
                                    PRIMARY KEY(`mediaKey`)
                                )
                                """.trimIndent(),
                            )
                            OmniDatabase.MIGRATION_1_2.migrate(db)
                            OmniDatabase.MIGRATION_2_3.migrate(db)
                            OmniDatabase.MIGRATION_3_4.migrate(db)
                            OmniDatabase.MIGRATION_4_5.migrate(db)
                            OmniDatabase.MIGRATION_5_6.migrate(db)
                            OmniDatabase.MIGRATION_6_7.migrate(db)
                            OmniDatabase.MIGRATION_7_8.migrate(db)
                        }

                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        supportHelper.writableDatabase.use { v8Db ->
            v8Db.execSQL(
                """
                INSERT INTO `anime_detail_cache` (
                    `anilistId`, `title`, `nativeTitle`, `coverImageUrl`, `bannerImageUrl`,
                    `synopsis`, `genresCsv`, `tagsCsv`, `averageScore`, `episodeCount`,
                    `status`, `seasonYear`, `format`, `cachedAt`, `expiresAt`
                ) VALUES (
                    777, 'Existing Cached Anime', NULL, 'https://s4.anilist.co/777.jpg', NULL,
                    'Preserved synopsis', 'Action|Fantasy', 'Magic', 88, 24,
                    'FINISHED', 2024, 'TV', 1000, 999999
                )
                """.trimIndent(),
            )
        }
        supportHelper.close()

        // Open with Room v9 applying full non-destructive migration chain including MIGRATION_8_9
        val migratedDb = Room.databaseBuilder(context, OmniDatabase::class.java, dbName)
            .addMigrations(
                OmniDatabase.MIGRATION_1_2,
                OmniDatabase.MIGRATION_2_3,
                OmniDatabase.MIGRATION_3_4,
                OmniDatabase.MIGRATION_4_5,
                OmniDatabase.MIGRATION_5_6,
                OmniDatabase.MIGRATION_6_7,
                OmniDatabase.MIGRATION_7_8,
                OmniDatabase.MIGRATION_8_9,
                OmniDatabase.MIGRATION_9_10,
            )
            .allowMainThreadQueries()
            .build()

        try {
            val preserved = migratedDb.animeMetadataCacheDao().getDetail(777)
            assertNotNull(preserved)
            assertEquals("Existing Cached Anime", preserved!!.title)
            assertEquals("Preserved synopsis", preserved.synopsis)
            assertNull(preserved.studio)
            assertEquals("[]", preserved.streamingLinksJson)

            // Verify new v9 columns persist and decode safely
            val updated = preserved.copy(
                studio = "ufotable",
                trailerYoutubeId = "VQGCKyvzIM4",
                trailerSite = "youtube",
                streamingLinksJson = AnimeDetailCacheEntity.encodeStreamingLinks(
                    listOf(
                        AnimeStreamingLink("Crunchyroll", "https://www.crunchyroll.com/series/777"),
                        AnimeStreamingLink("BlockedJS", "javascript:alert(1)"),
                    ),
                ),
            )
            migratedDb.animeMetadataCacheDao().upsertDetail(updated)

            val restored = migratedDb.animeMetadataCacheDao().getDetail(777)!!.toDomain()
            assertEquals("ufotable", restored.studio)
            assertEquals("VQGCKyvzIM4", restored.trailerYoutubeId)
            assertEquals(1, restored.streamingLinks.size)
            assertEquals("Crunchyroll", restored.streamingLinks.first().site)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
