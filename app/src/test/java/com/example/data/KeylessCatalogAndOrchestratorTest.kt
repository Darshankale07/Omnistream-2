package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.AnimeStreamHeaders
import com.example.data.local.OmniDatabase
import com.example.data.local.dao.MediaStreamCacheDao
import com.example.data.local.entity.MediaStreamCacheEntity
import com.example.data.remote.api.CinemetaApi
import com.example.data.remote.api.ImdbSuggestionApi
import com.example.data.remote.dto.CinemetaCatalogResponseDto
import com.example.data.remote.dto.CinemetaMetaDto
import com.example.data.remote.dto.CinemetaMetaResponseDto
import com.example.data.remote.dto.CinemetaVideoDto
import com.example.data.remote.dto.ImdbSuggestionImageDto
import com.example.data.remote.dto.ImdbSuggestionItemDto
import com.example.data.remote.dto.ImdbSuggestionResponseDto
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderCircuitBreaker
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.repository.CinemetaRepository
import com.example.data.repository.ImdbSuggestionRepository
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamAudioVariant
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.player.SubtitleBgOpacityOption
import com.example.ui.player.SubtitleColorOption
import com.example.ui.player.SubtitleSizeOption
import com.example.ui.player.SubtitleStylePreferences
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeylessCatalogAndOrchestratorTest {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    // -------------------------------------------------------------------------
    // 1. Keyless Cinemeta + Live Fallback + Adult/HTTPS Filtering
    // -------------------------------------------------------------------------

    @Test
    fun `cinemeta repository filters adult entries enforces https posters and merges live imdb rating`() = runTest {
        val primaryApi = object : CinemetaApi {
            override suspend fun getTopMovies(): CinemetaCatalogResponseDto = CinemetaCatalogResponseDto(
                metas = listOf(
                    CinemetaMetaDto(
                        id = "tt15398776",
                        name = "Oppenheimer",
                        year = "2023",
                        imdbRating = "8.3",
                        poster = "https://images.metahub.space/poster/medium/tt15398776/img",
                        genres = listOf("Biography", "Drama"),
                    ),
                    CinemetaMetaDto(
                        id = "tt9999999",
                        name = "Blocked Adult Entry",
                        year = "2024",
                        poster = "https://example.com/adult.jpg",
                        genres = listOf("Adult", "Erotica"),
                    ),
                    CinemetaMetaDto(
                        id = "tt0111161",
                        name = "Shawshank",
                        year = "1994",
                        imdbRating = "9.3",
                        poster = "http://insecure.example.com/poster.jpg",
                        genres = listOf("Drama"),
                    ),
                ),
            )

            override suspend fun getTopSeries(): CinemetaCatalogResponseDto = CinemetaCatalogResponseDto(emptyList())

            override suspend fun searchCatalog(type: String, encodedQuery: String): CinemetaCatalogResponseDto =
                CinemetaCatalogResponseDto(emptyList())

            override suspend fun getMeta(type: String, imdbId: String): CinemetaMetaResponseDto =
                CinemetaMetaResponseDto(
                    meta = CinemetaMetaDto(
                        id = imdbId,
                        name = "Breaking Bad",
                        year = "2008-2013",
                        imdbRating = null, // Missing rating triggers live fallback merge
                        poster = "https://images.metahub.space/poster/medium/$imdbId/img",
                        genres = listOf("Crime", "Drama"),
                        videos = emptyList(),
                    ),
                )
        }

        val liveApi = object : CinemetaApi {
            override suspend fun getTopMovies(): CinemetaCatalogResponseDto = CinemetaCatalogResponseDto(emptyList())
            override suspend fun getTopSeries(): CinemetaCatalogResponseDto = CinemetaCatalogResponseDto(emptyList())
            override suspend fun searchCatalog(type: String, encodedQuery: String): CinemetaCatalogResponseDto =
                CinemetaCatalogResponseDto(emptyList())

            override suspend fun getMeta(type: String, imdbId: String): CinemetaMetaResponseDto =
                CinemetaMetaResponseDto(
                    meta = CinemetaMetaDto(
                        id = imdbId,
                        name = "Breaking Bad",
                        imdbRating = "9.5",
                        videos = listOf(
                            CinemetaVideoDto(
                                id = "$imdbId:1:1",
                                title = "Pilot",
                                season = 1,
                                episode = 1,
                                released = "2008-01-20T00:00:00.000Z",
                            ),
                        ),
                    ),
                )
        }

        val repo = CinemetaRepository(primaryApi = primaryApi, liveApi = liveApi)
        val movies = repo.getTopMovies()
        assertEquals(2, movies.size)
        assertTrue(movies.none { it.exactId == "tt9999999" })
        assertEquals("https://images.metahub.space/poster/medium/tt15398776/img", movies[0].posterUrl)
        // Non-HTTPS poster URL is stripped to null
        assertNull(movies[1].posterUrl)

        val seriesDetails = repo.getDetails(imdbId = "tt0903747", isSeries = true)
        assertNotNull(seriesDetails)
        assertEquals(9.5, seriesDetails!!.ratings?.imdbRating ?: 0.0, 0.001)
        assertEquals(1, seriesDetails.seasons.size)
        assertEquals("Pilot", seriesDetails.initialSeasonEpisodes.first().title)
    }

    // -------------------------------------------------------------------------
    // 2. Keyless IMDb Suggestion Search Fallback (including "marco")
    // -------------------------------------------------------------------------

    @Test
    fun `imdb suggestion fallback resolves regional movie query marco into cinemeta movie items`() = runTest {
        var requestedFirstChar: String? = null
        var requestedSlug: String? = null

        val fakeSuggestionApi = object : ImdbSuggestionApi {
            override suspend fun suggest(firstChar: String, slug: String): ImdbSuggestionResponseDto {
                requestedFirstChar = firstChar
                requestedSlug = slug
                return ImdbSuggestionResponseDto(
                    items = listOf(
                        ImdbSuggestionItemDto(
                            id = "tt29383379",
                            title = "Marco",
                            qid = "movie",
                            year = 2024,
                            stars = "Unni Mukundan, Siddique",
                            image = ImdbSuggestionImageDto(
                                imageUrl = "https://m.media-amazon.com/images/M/marco_poster.jpg",
                            ),
                        ),
                        ImdbSuggestionItemDto(
                            id = "nm0000123", // Person entry must be filtered out
                            title = "Marco Actor",
                            qid = "name",
                        ),
                    ),
                )
            }
        }

        val repo = ImdbSuggestionRepository(fakeSuggestionApi)
        val results = repo.search("  Marco! ", moviesOnly = true)

        assertEquals("m", requestedFirstChar)
        assertEquals("marco", requestedSlug)
        assertEquals(1, results.size)
        assertEquals("tt29383379", results.first().exactId)
        assertEquals(MediaSource.CINEMETA_MOVIE, results.first().source)
        assertEquals("Marco", results.first().title)
        assertEquals("2024", results.first().year)
        assertEquals("https://m.media-amazon.com/images/M/marco_poster.jpg", results.first().posterUrl)
    }

    // -------------------------------------------------------------------------
    // 3. Circuit Breaker Failover, Switch Server & HTTP 403 Cache Eviction
    // -------------------------------------------------------------------------

    @Test
    fun `stream orchestrator trips 5m circuit breaker on 503 fails over to healthy mirror and recovers from cached 403`() =
        runTest {
            var nowMs = 1_000_000L
            val breaker = ProviderCircuitBreaker(
                circuitOpenDurationMs = 5L * 60L * 1000L,
                consecutiveFailureThreshold = 2,
                clock = { nowMs },
            )
            val cacheDao = FakeMediaStreamCacheDao()

            var server1Calls = 0
            var server1ShouldFail = true
            var server2Calls = 0

            val server1 = FakeStreamProvider(
                providerId = "server-primary",
                onResolve = { exactId ->
                    server1Calls++
                    if (server1ShouldFail) {
                        PlaybackResolutionResult.Failure(PlaybackErrorReason.NETWORK_ERROR)
                    } else {
                        PlaybackResolutionResult.Success(
                            ResolvedPlayback(
                                exactId = exactId,
                                source = MediaSource.CINEMETA_MOVIE,
                                title = "Marco",
                                streamUrl = "https://primary.example.com/hls/fresh-$server1Calls.m3u8",
                                mimeType = "application/x-mpegURL",
                                durationSeconds = 8700L,
                                isLive = false,
                                providerId = "server-primary",
                            ),
                        )
                    }
                },
            )
            val server2 = FakeStreamProvider(
                providerId = "server-mirror",
                onResolve = { exactId ->
                    kotlinx.coroutines.delay(40L)
                    server2Calls++
                    PlaybackResolutionResult.Success(
                        ResolvedPlayback(
                            exactId = exactId,
                            source = MediaSource.CINEMETA_MOVIE,
                            title = "Marco",
                            streamUrl = "https://mirror.example.com/hls/stream-$server2Calls.m3u8",
                            mimeType = "application/x-mpegURL",
                            durationSeconds = 8700L,
                            isLive = false,
                            providerId = "server-mirror",
                        ),
                    )
                },
            )

            val orchestrator = StreamOrchestrator(
                providersSupplier = { listOf(server1, server2) },
                streamCacheDao = cacheDao,
                moshi = moshi,
                circuitBreaker = breaker,
                clock = { nowMs },
            )

            // 1. Primary returns NETWORK_ERROR (mapped to 503) -> trips circuit open & fails over to mirror
            val firstResult = orchestrator.resolveStream(
                source = MediaSource.CINEMETA_MOVIE,
                exactId = "tt29383379",
            )
            assertTrue(firstResult is PlaybackResolutionResult.Success)
            val firstPlayback = (firstResult as PlaybackResolutionResult.Success).playback
            assertEquals("server-mirror", firstPlayback.providerId)
            assertTrue(breaker.isCircuitOpen("server-primary"))
            assertEquals(1, server1Calls)
            assertEquals(1, server2Calls)

            // 2. Subsequent resolve within TTL returns cached playback without calling providers
            val cachedResult = orchestrator.resolveStream(
                source = MediaSource.CINEMETA_MOVIE,
                exactId = "tt29383379",
            )
            assertTrue(cachedResult is PlaybackResolutionResult.Success)
            assertTrue((cachedResult as PlaybackResolutionResult.Success).playback.fromCache)
            assertEquals(1, server2Calls)

            // 3. ExoPlayer hits HTTP 403 on cached mirror URL -> evicts cache and retries mirror once
            val recoveredFromCache = orchestrator.recoverAfterHttpError(
                source = MediaSource.CINEMETA_MOVIE,
                exactId = "tt29383379",
                failedProviderId = "server-mirror",
                httpStatusCode = 403,
                wasFromCache = true,
                alreadyRetriedSameProvider = false,
            )
            assertTrue(recoveredFromCache is PlaybackResolutionResult.Success)
            val refreshed = (recoveredFromCache as PlaybackResolutionResult.Success).playback
            assertEquals("server-mirror", refreshed.providerId)
            assertEquals("https://mirror.example.com/hls/stream-2.m3u8", refreshed.streamUrl)
            assertFalse(refreshed.fromCache)
            assertEquals(2, server2Calls)

            // 4. Advance clock past 5 minutes so primary circuit closes, then Switch Server to primary
            nowMs += (5L * 60L * 1000L) + 1_000L
            assertFalse(breaker.isCircuitOpen("server-primary"))
            server1ShouldFail = false
            val switched = orchestrator.resolveStream(
                source = MediaSource.CINEMETA_MOVIE,
                exactId = "tt29383379",
                preferredProviderId = "server-primary",
                forceRefresh = true,
            )
            assertTrue(switched is PlaybackResolutionResult.Success)
            assertEquals("server-primary", (switched as PlaybackResolutionResult.Success).playback.providerId)
        }

    // -------------------------------------------------------------------------
    // 4. Preferred Dubbed Audio Auto-Selection & Subtitle Styling
    // -------------------------------------------------------------------------

    @Test
    fun `stream orchestrator auto-selects preferred Hindi dub variant and subtitle bg opacity resolves correctly`() {
        val originalPlayback = ResolvedPlayback(
            exactId = "tt29383379",
            source = MediaSource.CINEMETA_MOVIE,
            title = "Marco",
            streamUrl = "https://cdn.example.com/ml/master.m3u8",
            mimeType = "application/x-mpegURL",
            durationSeconds = 8700L,
            isLive = false,
            activeAudioVariantId = "dub-ml",
            availableAudioVariants = listOf(
                StreamAudioVariant(
                    id = "dub-ml",
                    label = "Malayalam (Original)",
                    languageCode = "ml",
                    streamUrl = "https://cdn.example.com/ml/master.m3u8",
                ),
                StreamAudioVariant(
                    id = "dub-hi",
                    label = "Hindi Dub",
                    languageCode = "hi",
                    streamUrl = "https://cdn.example.com/hi/master.m3u8",
                    headers = AnimeStreamHeaders(referer = "https://cdn.example.com/"),
                ),
                StreamAudioVariant(
                    id = "dub-ta",
                    label = "Tamil Dub",
                    languageCode = "ta",
                    streamUrl = "https://cdn.example.com/ta/master.m3u8",
                ),
            ),
        )

        val selected = StreamOrchestrator.applyPreferredAudioVariant(
            playback = originalPlayback,
            preferredAudioLanguage = AudioLanguagePreference.HINDI,
        )
        assertEquals("dub-hi", selected.activeAudioVariantId)
        assertEquals("https://cdn.example.com/hi/master.m3u8", selected.streamUrl)
        assertEquals("https://cdn.example.com/", selected.headers.referer)

        assertEquals(AudioLanguagePreference.HINDI, AudioLanguagePreference.fromCodeOrDefault("hi-IN"))
        assertEquals(AudioLanguagePreference.TAMIL, AudioLanguagePreference.fromCodeOrDefault("dub-ta"))
        assertEquals(SubtitleLanguagePreference.ENGLISH, SubtitleLanguagePreference.fromCodeOrDefault("en-US"))
        assertEquals(SubtitleLanguagePreference.HINDI, SubtitleLanguagePreference.fromCodeOrDefault("hin"))

        val style = SubtitleStylePreferences(
            size = SubtitleSizeOption.LARGE,
            color = SubtitleColorOption.YELLOW,
            backgroundOpacity = SubtitleBgOpacityOption.HIGH,
        )
        assertEquals(0xD9000000.toInt(), style.backgroundOpacity.argbBackgroundColor)
        assertEquals(
            SubtitleBgOpacityOption.TRANSPARENT,
            SubtitleBgOpacityOption.fromNameOrDefault("TRANSPARENT"),
        )
    }

    // -------------------------------------------------------------------------
    // 5. Room MIGRATION_5_6 Non-Destructive Upgrade Test (v5 -> v6)
    // -------------------------------------------------------------------------

    @Test
    fun `room migration 5 to 6 preserves existing media stream cache rows and adds new columns`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "omnistream_migration_5_6_test.db"
        context.deleteDatabase(dbName)

        // Create a v5 schema database via FrameworkSQLiteOpenHelperFactory
        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        createV1CoreTables(db)
                        OmniDatabase.MIGRATION_1_2.migrate(db)
                        OmniDatabase.MIGRATION_2_3.migrate(db)
                        OmniDatabase.MIGRATION_3_4.migrate(db)
                        OmniDatabase.MIGRATION_4_5.migrate(db)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        helper.writableDatabase.use { v5Db ->
            v5Db.execSQL(
                """
                INSERT INTO `media_stream_cache` (
                    `cacheKey`, `tmdbId`, `mediaType`, `seasonNumber`, `episodeNumber`,
                    `providerId`, `streamUrl`, `mimeType`, `refererHeader`, `originHeader`,
                    `userAgentHeader`, `subtitlesJson`, `cachedAt`, `expiresAt`
                ) VALUES (
                    'movie:550', 550, 'TMDB_MOVIE', 0, 0,
                    'http_media_adapter', 'https://cdn.example.com/550/index.m3u8', 'application/x-mpegURL',
                    'https://cdn.example.com/', NULL, NULL, '[]', 1000, 9999999999999
                )
                """.trimIndent(),
            )
        }
        helper.close()

        // Open with Room v8 applying full migration chain MIGRATION_1_2 .. MIGRATION_7_8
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
                OmniDatabase.MIGRATION_10_11,
                OmniDatabase.MIGRATION_11_12,
            )
            .allowMainThreadQueries()
            .build()

        try {
            val restored = migratedDb.mediaStreamCacheDao().getByKey("movie:550")
            assertNotNull(restored)
            assertEquals("https://cdn.example.com/550/index.m3u8", restored!!.streamUrl)
            assertEquals("", restored.contentId)
            assertEquals("auto", restored.audioVariant)
            assertEquals("[]", restored.variantsJson)

            // Verify new v6 fields can be written and queried back
            migratedDb.mediaStreamCacheDao().upsert(
                restored.copy(
                    cacheKey = "movie:tt29383379",
                    contentId = "tt29383379",
                    audioVariant = "dub-hi",
                    variantsJson = """[{"id":"dub-hi","label":"Hindi","streamUrl":"https://cdn.example.com/hi.m3u8"}]""",
                ),
            )
            val newRow = migratedDb.mediaStreamCacheDao().getByKey("movie:tt29383379")
            assertNotNull(newRow)
            assertEquals("tt29383379", newRow!!.contentId)
            assertEquals("dub-hi", newRow.audioVariant)
            assertTrue(newRow.variantsJson.contains("dub-hi"))
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    private fun createV1CoreTables(db: SupportSQLiteDatabase) {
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
    }

    private class FakeStreamProvider(
        override val providerId: String,
        private val onResolve: suspend (String) -> PlaybackResolutionResult,
    ) : MediaStreamProvider {
        override suspend fun isConfigured(): Boolean = true
        override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult = onResolve(tmdbId.toString())
        override suspend fun resolveEpisodeStream(tmdbId: Long, seasonNumber: Int, episodeNumber: Int): PlaybackResolutionResult =
            onResolve(tmdbId.toString())

        override suspend fun resolveMovieByExactId(exactId: String, source: MediaSource): PlaybackResolutionResult =
            onResolve(exactId)

        override suspend fun resolveEpisodeByExactId(
            exactId: String,
            source: MediaSource,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = onResolve(exactId)
    }

    private class FakeMediaStreamCacheDao : MediaStreamCacheDao {
        private val store = LinkedHashMap<String, MediaStreamCacheEntity>()
        override suspend fun getByKey(cacheKey: String): MediaStreamCacheEntity? = store[cacheKey]
        override suspend fun upsert(entity: MediaStreamCacheEntity) {
            store[entity.cacheKey] = entity
        }

        override suspend fun deleteByKey(cacheKey: String) {
            store.remove(cacheKey)
        }

        override suspend fun deleteExpired(nowMs: Long) {
            val expired = store.values.filter { it.expiresAt <= nowMs }.map { it.cacheKey }
            expired.forEach { store.remove(it) }
        }

        override suspend fun clearAll() {
            store.clear()
        }
    }
}
