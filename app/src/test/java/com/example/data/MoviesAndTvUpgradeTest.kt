package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.core.SecureSettingsStore
import com.example.data.local.OmniDatabase
import com.example.data.remote.TmdbAuthInterceptor
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.api.TvMazeApi
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.data.remote.dto.TmdbBelongsToCollectionDto
import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbMediaDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbProviderDto
import com.example.data.remote.dto.TmdbRegionProvidersDto
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import com.example.data.remote.dto.TmdbWatchProvidersResponseDto
import com.example.data.remote.dto.TvMazeCastEntryDto
import com.example.data.remote.dto.TvMazeCharacterDto
import com.example.data.remote.dto.TvMazeEmbeddedDto
import com.example.data.remote.dto.TvMazeEpisodeDto
import com.example.data.remote.dto.TvMazeImageDto
import com.example.data.remote.dto.TvMazePersonDto
import com.example.data.remote.dto.TvMazeRatingDto
import com.example.data.remote.dto.TvMazeScheduleEntryDto
import com.example.data.remote.dto.TvMazeSearchResultDto
import com.example.data.remote.dto.TvMazeShowDto
import com.example.data.remote.provider.HttpMediaStreamProvider
import com.example.data.remote.provider.MediaStreamCoordinator
import com.example.data.repository.CatalogRepository
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RepoResult
import com.example.data.repository.SearchCategory
import com.example.domain.model.HomeSection
import com.example.domain.model.MediaCollectionCategory
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.resolver.PlaybackResolver
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MoviesAndTvUpgradeTest {

    private lateinit var context: Context
    private lateinit var database: OmniDatabase
    private lateinit var settingsStore: SecureSettingsStore
    private lateinit var moshi: Moshi

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SecureSettingsStore(context)
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `tmdb auth interceptor routes zero-config requests to https proxy and enforces include_adult false`() {
        var capturedUrl = ""
        var capturedAuthHeader: String? = null

        val interceptor = TmdbAuthInterceptor(
            keyProvider = { null },
            proxyBaseUrlProvider = { "https://proxy.omnistream.example/v3" },
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                capturedUrl = chain.request().url.toString()
                capturedAuthHeader = chain.request().header("Authorization")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val response = client.newCall(
            Request.Builder().url("https://api.themoviedb.org/3/trending/all/week?page=1").build(),
        ).execute()
        response.close()

        assertTrue(
            "Expected proxy URL, got $capturedUrl",
            capturedUrl.startsWith("https://proxy.omnistream.example/v3/trending/all/week"),
        )
        assertTrue("Expected include_adult=false in $capturedUrl", capturedUrl.contains("include_adult=false"))
        assertFalse("Should not inject api_key when using proxy", capturedUrl.contains("api_key="))
        assertEquals(null, capturedAuthHeader)
    }

    @Test
    fun `tmdb auth interceptor uses direct api when optional developer key is set`() {
        var capturedUrl = ""

        val interceptor = TmdbAuthInterceptor(
            keyProvider = { "dev_v3_key_12345" },
            proxyBaseUrlProvider = { "https://proxy.omnistream.example/3" },
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                capturedUrl = chain.request().url.toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val response = client.newCall(
            Request.Builder().url("https://api.themoviedb.org/3/movie/popular?page=1").build(),
        ).execute()
        response.close()

        assertTrue(capturedUrl.startsWith("https://api.themoviedb.org/3/movie/popular"))
        assertTrue(capturedUrl.contains("api_key=dev_v3_key_12345"))
        assertTrue(capturedUrl.contains("include_adult=false"))
    }

    @Test
    fun `catalog repository falls back to keyless tvmaze when tmdb proxy is rate limited or unreachable`() = runBlocking {
        val rateLimitedTmdbApi = object : BaseFailingTmdbApi() {
            override suspend fun getTrendingAll(includeAdult: Boolean, page: Int): TmdbPagedResponse {
                throw HttpException(
                    retrofit2.Response.error<TmdbPagedResponse>(
                        429,
                        "rate limited".toResponseBody("text/plain".toMediaType()),
                    ),
                )
            }

            override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse {
                throw IOException("proxy unreachable")
            }
        }

        val fakeTvMazeApi = FakeTvMazeApi()
        val repo = CatalogRepository(
            tmdbApi = rateLimitedTmdbApi,
            archiveApi = EmptyArchiveApi(),
            iptvApi = EmptyIptvApi(),
            catalogCacheDao = database.catalogCacheDao(),
            playbackResolver = PlaybackResolver(EmptyArchiveApi(), EmptyIptvApi()),
            tvMazeApi = fakeTvMazeApi,
        )

        // Trending falls back to TVmaze schedule
        val trendingResult = repo.refreshHomeSection(HomeSection.TRENDING)
        assertTrue(trendingResult is RepoResult.Success)
        val trendingItems = (trendingResult as RepoResult.Success).data
        assertEquals(1, trendingItems.size)
        assertEquals(MediaSource.TVMAZE_TV, trendingItems.first().source)
        assertEquals("169", trendingItems.first().exactId)

        // TV search falls back to TVmaze search
        val searchResult = repo.search(SearchCategory.TV, "Breaking Bad")
        assertTrue(searchResult is RepoResult.Success)
        val searchItems = (searchResult as RepoResult.Success).data
        assertEquals(1, searchItems.size)
        assertEquals("Breaking Bad", searchItems.first().title)
        assertEquals(MediaSource.TVMAZE_TV, searchItems.first().source)

        // TVmaze details loads seasons, episodes, cast, and flags fallback
        val detailsResult = repo.getDetails(MediaSource.TVMAZE_TV, "169")
        assertTrue(detailsResult is RepoResult.Success)
        val details = (detailsResult as RepoResult.Success).data
        assertTrue(details.isTvMazeFallback)
        assertEquals(2, details.seasons.size)
        assertEquals(1, details.initialSeasonEpisodes.size)
        assertEquals("Pilot", details.initialSeasonEpisodes.first().title)
        assertEquals("Bryan Cranston", details.cast.first().name)
    }

    @Test
    fun `movie details defaults watch providers region to IN and loads franchise collection`() = runBlocking {
        val tmdbApi = object : BaseFailingTmdbApi() {
            override suspend fun getMovieDetails(
                movieId: Long,
                appendToResponse: String,
                includeAdult: Boolean,
            ): TmdbDetailsDto = TmdbDetailsDto(
                id = 603L,
                title = "The Matrix",
                overview = "A hacker discovers reality is a simulation.",
                releaseDate = "1999-03-31",
                runtime = 136,
                voteAverage = 8.7,
                belongsToCollection = TmdbBelongsToCollectionDto(id = 2344L, name = "The Matrix Collection"),
                watchProviders = TmdbWatchProvidersResponseDto(
                    results = mapOf(
                        "IN" to TmdbRegionProvidersDto(
                            link = "https://www.themoviedb.org/movie/603/watch?locale=IN",
                            flatrate = listOf(TmdbProviderDto(8, "Netflix India", "/netflix.png")),
                        ),
                        "US" to TmdbRegionProvidersDto(
                            link = "https://www.themoviedb.org/movie/603/watch?locale=US",
                            flatrate = listOf(TmdbProviderDto(1899, "Max", "/max.png")),
                        ),
                    ),
                ),
            )

            override suspend fun getCollectionDetails(
                collectionId: Long,
                includeAdult: Boolean,
            ): TmdbCollectionDetailsDto = TmdbCollectionDetailsDto(
                id = 2344L,
                name = "The Matrix Collection",
                parts = listOf(
                    TmdbMediaDto(id = 604L, title = "The Matrix Reloaded", releaseDate = "2003-05-15"),
                    TmdbMediaDto(id = 603L, title = "The Matrix", releaseDate = "1999-03-31"),
                ),
            )
        }

        val repo = CatalogRepository(
            tmdbApi = tmdbApi,
            archiveApi = EmptyArchiveApi(),
            iptvApi = EmptyIptvApi(),
            catalogCacheDao = database.catalogCacheDao(),
            playbackResolver = PlaybackResolver(EmptyArchiveApi(), EmptyIptvApi()),
        )

        val result = repo.getDetails(MediaSource.TMDB_MOVIE, "603")
        assertTrue(result is RepoResult.Success)
        val details = (result as RepoResult.Success).data
        assertEquals("IN", details.watchProviders?.regionCode)
        assertEquals("Netflix India", details.watchProviders?.providers?.first()?.name)
        assertNotNull(details.franchiseCollection)
        assertEquals("The Matrix Collection", details.franchiseCollection?.name)
        // Sorted chronologically by release year
        assertEquals("603", details.franchiseCollection?.parts?.first()?.exactId)
        assertEquals("604", details.franchiseCollection?.parts?.last()?.exactId)
    }

    @Test
    fun `room migration 3 to 4 preserves watchlist and migrates rows into media_collection`() {
        val dbName = "migration_v3_v4_test.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(3) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS watchlist (
                                    mediaKey TEXT NOT NULL PRIMARY KEY,
                                    exactId TEXT NOT NULL,
                                    source TEXT NOT NULL,
                                    title TEXT NOT NULL,
                                    subtitle TEXT NOT NULL,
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
                                INSERT INTO watchlist
                                (mediaKey, exactId, source, title, subtitle, posterUrl, backdropUrl, year, rating, durationSeconds, addedAt)
                                VALUES
                                ('TMDB_TV:1399', '1399', 'TMDB_TV', 'Game of Thrones', 'Drama', 'https://img/p.jpg', NULL, '2011', 8.4, NULL, 1700000000000)
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )

        val db = helper.writableDatabase
        OmniDatabase.MIGRATION_3_4.migrate(db)

        // Verify watchlist row still exists intact
        db.query("SELECT title FROM watchlist WHERE mediaKey = 'TMDB_TV:1399'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Game of Thrones", cursor.getString(0))
        }

        // Verify non-destructive copy into media_collection with SERIES mediaType + PLAN_TO_WATCH status
        db.query(
            "SELECT mediaType, status, lastWatchedSeason, lastWatchedEpisode FROM media_collection WHERE mediaKey = 'TMDB_TV:1399'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("SERIES", cursor.getString(0))
            assertEquals("PLAN_TO_WATCH", cursor.getString(1))
            assertEquals(1, cursor.getInt(2))
            assertEquals(1, cursor.getInt(3))
        }

        // Verify episode_progress and media_stream_cache tables exist and accept inserts
        db.execSQL(
            """
            INSERT INTO episode_progress
            (episodeKey, mediaKey, seasonNumber, episodeNumber, episodeTitle, positionMs, durationMs, watched, updatedAt)
            VALUES
            ('TMDB_TV:1399:S1:E2', 'TMDB_TV:1399', 1, 2, 'The Kingsroad', 120000, 3300000, 0, 1700000100000)
            """.trimIndent(),
        )
        db.query("SELECT episodeTitle, positionMs FROM episode_progress WHERE episodeKey = 'TMDB_TV:1399:S1:E2'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("The Kingsroad", cursor.getString(0))
            assertEquals(120000L, cursor.getLong(1))
        }

        db.close()
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `library repository tracks categorized collections and tv season episode progress`() = runBlocking {
        val libraryRepository = LibraryRepository(
            watchlistDao = database.watchlistDao(),
            playbackHistoryDao = database.playbackHistoryDao(),
            mediaCollectionDao = database.mediaCollectionDao(),
            episodeProgressDao = database.episodeProgressDao(),
        )

        val seriesItem = MediaItem(
            exactId = "1396",
            source = MediaSource.TMDB_TV,
            title = "Breaking Bad",
            year = "2008",
        )

        libraryRepository.setCollectionStatus(seriesItem, MediaCollectionStatus.PLAN_TO_WATCH, totalEpisodes = 62)
        val savedEntry = libraryRepository.observeCollectionEntry(MediaSource.TMDB_TV, "1396").first()
        assertNotNull(savedEntry)
        assertEquals(MediaCollectionCategory.SERIES, savedEntry?.category)
        assertEquals(MediaCollectionStatus.PLAN_TO_WATCH, savedEntry?.status)

        // Save mid-episode playback progress for S2 E5 -> updates playback_history & episode_progress WITHOUT mutating media_collection
        libraryRepository.savePlaybackProgress(
            item = seriesItem,
            positionMs = 420_000L,
            durationMs = 2_800_000L,
            seasonNumber = 2,
            episodeNumber = 5,
            episodeTitle = "Breakage",
        )

        val untouchedCollection = libraryRepository.observeCollectionEntry(MediaSource.TMDB_TV, "1396").first()
        assertEquals(MediaCollectionStatus.PLAN_TO_WATCH, untouchedCollection?.status)
        val historyEntry = libraryRepository.observePlaybackHistoryEntry(MediaSource.TMDB_TV, "1396").first()
        assertNotNull(historyEntry)
        assertEquals(2, historyEntry?.seasonNumber)
        assertEquals(5, historyEntry?.episodeNumber)
        assertEquals(420_000L, historyEntry?.positionMs)

        // Save >= 90% progress -> marks episode watched automatically
        libraryRepository.savePlaybackProgress(
            item = seriesItem,
            positionMs = 2_600_000L,
            durationMs = 2_800_000L,
            seasonNumber = 2,
            episodeNumber = 5,
            episodeTitle = "Breakage",
        )
        val epProgress = libraryRepository.observeEpisodeProgress(MediaSource.TMDB_TV, "1396").first()
        assertEquals(1, epProgress.size)
        val s2e5 = epProgress[2 to 5]
        assertNotNull(s2e5)
        assertTrue(s2e5!!.watched)
        assertEquals(2, s2e5.seasonNumber)
        assertEquals(5, s2e5.episodeNumber)
    }

    @Test
    fun `strict id media stream resolution forwards headers and subtitles rejects mismatches and recovers cache`() = runBlocking {
        val networkCalls = AtomicInteger(0)

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val callNum = networkCalls.incrementAndGet()
                val body = when {
                    url.endsWith("/movie/603") -> """
                        {
                          "tmdbId": 603,
                          "headers": {
                            "Referer": "https://cdn.omnistream.example/",
                            "Origin": "https://cdn.omnistream.example",
                            "User-Agent": "OmniStreamPlayer/1.0"
                          },
                          "sources": [
                            { "url": "https://cdn.omnistream.example/movie/603/v$callNum/master.m3u8", "isM3U8": true }
                          ],
                          "subtitles": [
                            { "url": "https://cdn.omnistream.example/movie/603/en.vtt", "lang": "en", "label": "English" }
                          ]
                        }
                    """.trimIndent()

                    url.endsWith("/tv/1396/2/5") -> """
                        {
                          "tmdbId": 1396,
                          "season": 2,
                          "episode": 5,
                          "sources": [
                            { "url": "https://cdn.omnistream.example/tv/1396/s2e5/master.m3u8", "isM3U8": true }
                          ]
                        }
                    """.trimIndent()

                    url.endsWith("/tv/1396/2/99") -> """
                        {
                          "tmdbId": 1396,
                          "season": 2,
                          "episode": 1,
                          "sources": [
                            { "url": "https://cdn.omnistream.example/tv/1396/wrong.m3u8", "isM3U8": true }
                          ]
                        }
                    """.trimIndent()

                    url.endsWith("/movie/999") -> """
                        {
                          "tmdbId": 999,
                          "sources": [
                            { "url": "http://insecure.example/video.m3u8", "isM3U8": true }
                          ]
                        }
                    """.trimIndent()

                    else -> """{"sources":[]}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val provider = HttpMediaStreamProvider(
            httpClient = mockClient,
            moshi = moshi,
            baseUrlProvider = { "https://stream.omnistream.example" },
        )
        val coordinator = MediaStreamCoordinator(
            primaryProvider = provider,
            streamCacheDao = database.mediaStreamCacheDao(),
            moshi = moshi,
        )
        val resolver = PlaybackResolver(
            archiveApi = EmptyArchiveApi(),
            iptvApi = EmptyIptvApi(),
            mediaStreamCoordinator = coordinator,
        )

        // 1. Movie resolves by exact tmdbId with headers & external .vtt subtitles
        val movieRes = resolver.resolve(MediaSource.TMDB_MOVIE, "603")
        assertTrue(movieRes is PlaybackResolutionResult.Success)
        val movieStream = (movieRes as PlaybackResolutionResult.Success).playback
        assertEquals("https://cdn.omnistream.example/movie/603/v1/master.m3u8", movieStream.streamUrl)
        assertEquals("https://cdn.omnistream.example/", movieStream.headers.referer)
        assertEquals("https://cdn.omnistream.example", movieStream.headers.origin)
        assertEquals("OmniStreamPlayer/1.0", movieStream.headers.userAgent)
        assertEquals(1, movieStream.externalSubtitles.size)
        assertEquals("en", movieStream.externalSubtitles.first().language)
        assertFalse(movieStream.fromCache)

        // 2. Second resolution serves from Room stream cache without another network hit
        val cachedMovieRes = resolver.resolve(MediaSource.TMDB_MOVIE, "603")
        assertTrue(cachedMovieRes is PlaybackResolutionResult.Success)
        assertTrue((cachedMovieRes as PlaybackResolutionResult.Success).playback.fromCache)
        assertEquals(1, networkCalls.get())

        // 3. Cache invalidation + forceRefresh fetches fresh URL (simulating HTTP 403 recovery)
        resolver.invalidateMediaStreamCache(MediaSource.TMDB_MOVIE, "603")
        val refreshedRes = resolver.resolve(MediaSource.TMDB_MOVIE, "603", forceRefresh = true)
        assertTrue(refreshedRes is PlaybackResolutionResult.Success)
        assertEquals(
            "https://cdn.omnistream.example/movie/603/v2/master.m3u8",
            (refreshedRes as PlaybackResolutionResult.Success).playback.streamUrl,
        )

        // 4. TV episode resolves strictly by tmdbId + season + episode
        val tvRes = resolver.resolve(MediaSource.TMDB_TV, "1396", seasonNumber = 2, episodeNumber = 5)
        assertTrue(tvRes is PlaybackResolutionResult.Success)
        val tvStream = (tvRes as PlaybackResolutionResult.Success).playback
        assertEquals(2, tvStream.seasonNumber)
        assertEquals(5, tvStream.episodeNumber)

        // 5. Mismatched episode echo is strictly rejected
        val mismatchRes = resolver.resolve(MediaSource.TMDB_TV, "1396", seasonNumber = 2, episodeNumber = 99)
        assertTrue(mismatchRes is PlaybackResolutionResult.Failure)
        assertEquals(PlaybackErrorReason.ID_MISMATCH, (mismatchRes as PlaybackResolutionResult.Failure).reason)

        // 6. Non-HTTPS stream URL is strictly blocked
        val insecureRes = resolver.resolve(MediaSource.TMDB_MOVIE, "999")
        assertTrue(insecureRes is PlaybackResolutionResult.Failure)
        assertEquals(PlaybackErrorReason.NON_HTTPS_STREAM, (insecureRes as PlaybackResolutionResult.Failure).reason)

        // 7. TVmaze IDs are NEVER sent to MediaStreamProvider (prevents cross-ID mismatch)
        val tvMazeRes = resolver.resolve(MediaSource.TVMAZE_TV, "169", seasonNumber = 1, episodeNumber = 1)
        assertTrue(tvMazeRes is PlaybackResolutionResult.Failure)
        assertEquals(PlaybackErrorReason.INVALID_SOURCE, (tvMazeRes as PlaybackResolutionResult.Failure).reason)

        // 8. TMDB_TV without season/episode is strictly rejected
        val missingEpRes = resolver.resolve(MediaSource.TMDB_TV, "1396")
        assertTrue(missingEpRes is PlaybackResolutionResult.Failure)
        assertEquals(PlaybackErrorReason.ID_MISMATCH, (missingEpRes as PlaybackResolutionResult.Failure).reason)
    }

    @Test
    fun `remote provider config parses tmdbProxy and moviesAndTv primary with developer override precedence`() = runBlocking {
        val remoteJson = """
            {
              "primary": { "type": "anivexa", "baseUrl": "https://anivexa.remote.example" },
              "fallback": { "type": "miruro", "baseUrl": "https://miruro.remote.example" },
              "tmdbProxy": { "baseUrl": "https://tmdb-proxy.remote.example/3" },
              "moviesAndTv": { "primary": { "baseUrl": "https://streams.remote.example" } }
            }
        """.trimIndent()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(remoteJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val dataStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create {
            java.io.File(context.cacheDir, "remote_config_movies_tv_test_${System.nanoTime()}.preferences_pb")
        }
        val configRepo = RemoteProviderConfigRepository(
            dataStore = dataStore,
            httpClient = mockHttp,
            moshi = moshi,
            developerAnivexaOverride = { settingsStore.getAnivexaBaseUrlOverride() },
            developerMiruroOverride = { settingsStore.getMiruroBaseUrlOverride() },
            developerTmdbProxyOverride = { settingsStore.getTmdbProxyBaseUrlOverride() },
            developerMoviesAndTvOverride = { settingsStore.getMoviesAndTvPrimaryUrlOverride() },
            configUrl = "https://config.omnistream.example/providers.json",
        )

        settingsStore.resetAllProviderOverrides()

        val remoteConfig = configRepo.refreshIfStale(forceRefresh = true)
        assertEquals(ProviderConfigSource.REMOTE_CONFIG, remoteConfig.source)
        assertEquals("https://tmdb-proxy.remote.example/3", remoteConfig.tmdbProxyBaseUrl)
        assertEquals("https://streams.remote.example", remoteConfig.moviesAndTvPrimaryBaseUrl)

        // Developer override takes highest precedence
        settingsStore.saveTmdbProxyBaseUrlOverride("https://dev-proxy.example/3")
        settingsStore.saveMoviesAndTvPrimaryUrlOverride("https://dev-streams.example")
        val overrideConfig = configRepo.getResolvedConfig()
        assertEquals(ProviderConfigSource.DEVELOPER_OVERRIDE, overrideConfig.source)
        assertEquals("https://dev-proxy.example/3", overrideConfig.tmdbProxyBaseUrl)
        assertEquals("https://dev-streams.example", overrideConfig.moviesAndTvPrimaryBaseUrl)
    }

    private open class BaseFailingTmdbApi : TmdbApi {
        override suspend fun getTrendingAll(includeAdult: Boolean, page: Int): TmdbPagedResponse =
            throw IOException("not stubbed")

        override suspend fun getPopularMovies(includeAdult: Boolean, page: Int): TmdbPagedResponse =
            throw IOException("not stubbed")

        override suspend fun discoverMovies(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ): TmdbPagedResponse = throw IOException("not stubbed")

        override suspend fun discoverTv(
            originalLanguage: String?,
            genres: String?,
            sortBy: String,
            includeAdult: Boolean,
            page: Int,
        ): TmdbPagedResponse = throw IOException("not stubbed")

        override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
            throw IOException("not stubbed")

        override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int): TmdbPagedResponse =
            throw IOException("not stubbed")

        override suspend fun getMovieDetails(
            movieId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = throw IOException("not stubbed")

        override suspend fun getTvDetails(
            tvId: Long,
            appendToResponse: String,
            includeAdult: Boolean,
        ): TmdbDetailsDto = throw IOException("not stubbed")

        override suspend fun getTvSeasonDetails(
            tvId: Long,
            seasonNumber: Int,
            includeAdult: Boolean,
        ): TmdbSeasonDetailsDto = throw IOException("not stubbed")

        override suspend fun getCollectionDetails(
            collectionId: Long,
            includeAdult: Boolean,
        ): TmdbCollectionDetailsDto = throw IOException("not stubbed")
    }

    private class FakeTvMazeApi : TvMazeApi {
        private val breakingBad = TvMazeShowDto(
            id = 169L,
            name = "Breaking Bad",
            summary = "<p>A chemistry teacher turns to making meth.</p>",
            language = "English",
            genres = listOf("Drama", "Crime", "Thriller"),
            premiered = "2008-01-20",
            averageRuntime = 60,
            rating = TvMazeRatingDto(average = 9.2),
            image = TvMazeImageDto(
                medium = "https://static.tvmaze.com/uploads/images/medium_portrait/0/2400.jpg",
                original = "https://static.tvmaze.com/uploads/images/original_untouched/0/2400.jpg",
            ),
            _embedded = TvMazeEmbeddedDto(
                episodes = listOf(
                    TvMazeEpisodeDto(id = 1, name = "Pilot", season = 1, number = 1, airdate = "2008-01-20", runtime = 58),
                    TvMazeEpisodeDto(id = 2, name = "Seven Thirty-Seven", season = 2, number = 1, airdate = "2009-03-08", runtime = 47),
                ),
                cast = listOf(
                    TvMazeCastEntryDto(
                        person = TvMazePersonDto(id = 10, name = "Bryan Cranston"),
                        character = TvMazeCharacterDto(name = "Walter White"),
                    ),
                ),
            ),
        )

        override suspend fun searchShows(query: String): List<TvMazeSearchResultDto> =
            listOf(TvMazeSearchResultDto(score = 0.99, show = breakingBad))

        override suspend fun getSchedule(country: String): List<TvMazeScheduleEntryDto> =
            listOf(TvMazeScheduleEntryDto(id = 1, name = "Pilot", season = 1, number = 1, show = breakingBad))

        override suspend fun getShows(page: Int): List<TvMazeShowDto> = listOf(breakingBad)

        override suspend fun getShowWithEpisodesAndCast(showId: Long, embeds: List<String>): TvMazeShowDto = breakingBad

        override suspend fun lookupShowByImdb(imdbId: String): TvMazeShowDto = breakingBad

        override suspend fun getEpisodes(showId: Long): List<TvMazeEpisodeDto> =
            breakingBad._embedded?.episodes.orEmpty()
    }

    private class EmptyArchiveApi : ArchiveApi {
        override suspend fun searchMovies(
            query: String,
            fields: List<String>,
            sort: String,
            rows: Int,
            page: Int,
            output: String,
        ): ArchiveSearchResponseDto = ArchiveSearchResponseDto()

        override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto =
            ArchiveMetadataResponseDto()
    }

    private class EmptyIptvApi : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = emptyList()
        override suspend fun getStreams(): List<IptvStreamDto> = emptyList()
    }
}
