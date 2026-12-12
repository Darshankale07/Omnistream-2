package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.core.SecureSettingsStore
import com.example.data.local.OmniDatabase
import com.example.data.local.entity.ContentReactionType
import com.example.data.local.entity.OfflineDownloadEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.MirrorHealthScorer
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.repository.LibraryRepository
import com.example.data.repository.RecommendationRepository
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.example.domain.model.StreamQualityOption
import com.example.domain.model.SubtitleLanguagePreference
import com.example.domain.recommendation.HybridRecommendationEngine
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReactionsEwmaAndPersonalizationTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var moshi: Moshi

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        libraryRepository = LibraryRepository(
            watchlistDao = db.watchlistDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
            mediaCollectionDao = db.mediaCollectionDao(),
        )
        moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // 1. Non-destructive Room migration MIGRATION_9_10
    @Test
    fun `Room MIGRATION_9_10 preserves watchlist and offline downloads while creating content_reactions and mirror_health`() {
        val dbName = "test_migration_9_10.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(9) {
                        override fun onCreate(sqLite: SupportSQLiteDatabase) {
                            sqLite.execSQL(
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
                            sqLite.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS offline_downloads (
                                    downloadId TEXT NOT NULL PRIMARY KEY,
                                    mediaId TEXT NOT NULL,
                                    mediaType TEXT NOT NULL,
                                    mediaSource TEXT NOT NULL,
                                    title TEXT NOT NULL,
                                    season INTEGER,
                                    episode INTEGER,
                                    episodeId TEXT,
                                    posterUrl TEXT,
                                    streamUrl TEXT NOT NULL,
                                    mimeType TEXT NOT NULL,
                                    qualityLabel TEXT NOT NULL,
                                    audioLanguage TEXT NOT NULL,
                                    refererHeader TEXT,
                                    originHeader TEXT,
                                    userAgentHeader TEXT,
                                    cookieHeader TEXT,
                                    localSubtitlePaths TEXT NOT NULL,
                                    bytesDownloaded INTEGER NOT NULL,
                                    totalBytes INTEGER NOT NULL,
                                    status TEXT NOT NULL,
                                    createdAt INTEGER NOT NULL
                                )
                                """.trimIndent(),
                            )
                            sqLite.execSQL(
                                """
                                INSERT INTO watchlist VALUES (
                                    'TMDB_MOVIE:27205', '27205', 'TMDB_MOVIE', 'Inception',
                                    'Sci-Fi • 2010', 'Dreams within dreams', NULL, NULL, '2010', 8.4, 8880, 1000
                                )
                                """.trimIndent(),
                            )
                            sqLite.execSQL(
                                """
                                INSERT INTO offline_downloads VALUES (
                                    'dl_1', '27205', 'MOVIE', 'TMDB_MOVIE', 'Inception',
                                    NULL, NULL, NULL, NULL, 'https://cdn.example.com/v.mp4',
                                    'video/mp4', '1080p', 'en', NULL, NULL, NULL, NULL,
                                    '[]', 500000, 500000, 'COMPLETED', 1000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(sqLite: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )

        val rawDb = helper.writableDatabase
        OmniDatabase.MIGRATION_9_10.migrate(rawDb)

        // Verify existing watchlist and offline_downloads rows are untouched
        rawDb.query("SELECT title FROM watchlist WHERE mediaKey = 'TMDB_MOVIE:27205'").use { cursor ->
            assertTrue("Watchlist row should survive MIGRATION_9_10", cursor.moveToFirst())
            assertEquals("Inception", cursor.getString(0))
        }
        rawDb.query("SELECT title, status FROM offline_downloads WHERE downloadId = 'dl_1'").use { cursor ->
            assertTrue("Offline download row should survive MIGRATION_9_10", cursor.moveToFirst())
            assertEquals("Inception", cursor.getString(0))
            assertEquals("COMPLETED", cursor.getString(1))
        }

        // Verify newly created content_reactions and mirror_health tables accept reads & writes
        rawDb.execSQL(
            """
            INSERT INTO content_reactions (mediaId, mediaType, title, reaction, genresJson, language, studioOrCast, updatedAt)
            VALUES ('TMDB_MOVIE:27205', 'MOVIE', 'Inception', 'LOVE', '["Sci-Fi","Thriller"]', 'English', 'Christopher Nolan', 2000)
            """.trimIndent(),
        )
        rawDb.query("SELECT reaction, language FROM content_reactions WHERE mediaId = 'TMDB_MOVIE:27205'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("LOVE", cursor.getString(0))
            assertEquals("English", cursor.getString(1))
        }

        rawDb.execSQL(
            """
            INSERT INTO mirror_health (hostKey, pfrScoreEwma, rebufferScoreEwma, rttScoreEwma, healthScore, sampleCount, updatedAt)
            VALUES ('cdn.fast.example', 0.92, 0.95, 0.88, 0.923, 5, 2000)
            """.trimIndent(),
        )
        rawDb.query("SELECT sampleCount FROM mirror_health WHERE hostKey = 'cdn.fast.example'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(5, cursor.getInt(0))
        }

        rawDb.close()
        context.deleteDatabase(dbName)
    }

    // 2. 3-tier reactions toggle, immediate Home filtering, and "Because You Loved" generation
    @Test
    fun `3-tier reactions toggle off, hide Not for me without nuking genre, and build Because You Loved row`(): Unit = runBlocking {
        val now = AtomicLong(10_000L)
        val recRepo = RecommendationRepository(
            telemetryDao = db.telemetryEventDao(),
            libraryRepository = libraryRepository,
            contentReactionDao = db.contentReactionDao(),
            isFamilyModeProvider = { false },
            clock = { now.getAndAdd(1_000L) },
        )

        val lovedSeed = sampleMedia(
            id = "tt1375666",
            title = "Inception",
            subtitle = "Sci-Fi • Thriller • Christopher Nolan",
            language = "en",
            rating = 8.8,
        )
        val strongMatch = sampleMedia(
            id = "tt0816692",
            title = "Interstellar",
            subtitle = "Sci-Fi • Drama • Christopher Nolan",
            language = "en",
            rating = 8.7,
        )
        val genreMatchNotForMe = sampleMedia(
            id = "tt9990001",
            title = "Generic Sci-Fi Flick",
            subtitle = "Sci-Fi • Action",
            language = "en",
            rating = 6.2,
        )
        val anotherGenreMatch = sampleMedia(
            id = "tt0133093",
            title = "The Matrix",
            subtitle = "Sci-Fi • Action",
            language = "en",
            rating = 8.7,
        )
        val unrelatedComedy = sampleMedia(
            id = "tt1112223",
            title = "Office Laughs",
            subtitle = "Comedy",
            language = "fr",
            rating = 7.0,
        )

        // LOVE then toggle-off then LOVE again
        val firstSave = recRepo.toggleReaction(
            mediaId = lovedSeed.mediaKey,
            mediaType = "MOVIE",
            title = lovedSeed.title,
            reaction = ContentReactionType.LOVE,
            genres = listOf("Sci-Fi", "Thriller"),
            language = "English",
            studioOrCast = "Christopher Nolan",
        )
        assertEquals(ContentReactionType.LOVE, firstSave)
        assertEquals(ContentReactionType.LOVE, recRepo.observeReaction(lovedSeed.mediaKey).first())

        // Re-tapping same reaction toggles it off
        val toggledOff = recRepo.toggleReaction(
            mediaId = lovedSeed.mediaKey,
            mediaType = "MOVIE",
            title = lovedSeed.title,
            reaction = ContentReactionType.LOVE,
            genres = listOf("Sci-Fi", "Thriller"),
            language = "English",
            studioOrCast = "Christopher Nolan",
        )
        assertNull("Re-tapping selected reaction should toggle it off", toggledOff)
        assertNull(recRepo.observeReaction(lovedSeed.mediaKey).first())

        // Re-apply LOVE on Inception and NOT_FOR_ME on Generic Sci-Fi Flick
        recRepo.toggleReaction(
            mediaId = lovedSeed.mediaKey,
            mediaType = "MOVIE",
            title = lovedSeed.title,
            reaction = ContentReactionType.LOVE,
            genres = listOf("Sci-Fi", "Thriller"),
            language = "English",
            studioOrCast = "Christopher Nolan",
        )
        recRepo.toggleReaction(
            mediaId = genreMatchNotForMe.mediaKey,
            mediaType = "MOVIE",
            title = genreMatchNotForMe.title,
            reaction = ContentReactionType.NOT_FOR_ME,
            genres = listOf("Sci-Fi", "Action"),
            language = "English",
        )

        val catalog = listOf(lovedSeed, strongMatch, genreMatchNotForMe, anotherGenreMatch, unrelatedComedy)

        // Immediate NOT_FOR_ME filtering hides only the disliked title while keeping other Sci-Fi titles
        val rankedHome = recRepo.rankForHome(catalog)
        assertFalse(
            "NOT_FOR_ME title must be hidden immediately from Home",
            rankedHome.any { it.mediaKey == genreMatchNotForMe.mediaKey },
        )
        assertTrue(
            "Broad Sci-Fi genre must remain accessible after a single Not for me",
            rankedHome.any { it.mediaKey == anotherGenreMatch.mediaKey },
        )
        val strongIdx = rankedHome.indexOfFirst { it.mediaKey == strongMatch.mediaKey }
        val unrelatedIdx = rankedHome.indexOfFirst { it.mediaKey == unrelatedComedy.mediaKey }
        assertTrue(
            "Strong LOVE match should rank ahead of unrelated title (strong=$strongIdx, unrelated=$unrelatedIdx)",
            strongIdx in 0 until unrelatedIdx,
        )

        // "Because You Loved Inception" row matches Sci-Fi/Nolan/English, excludes seed and NOT_FOR_ME
        val becauseRow = recRepo.buildBecauseYouLoved(catalog)
        assertNotNull("Because You Loved row should be generated when matches exist", becauseRow)
        assertEquals("Inception", becauseRow!!.sourceTitle)
        assertTrue(becauseRow.items.any { it.mediaKey == strongMatch.mediaKey })
        assertTrue(becauseRow.items.any { it.mediaKey == anotherGenreMatch.mediaKey })
        assertFalse("Seed title must not appear inside its own Because You Loved row", becauseRow.items.any { it.mediaKey == lovedSeed.mediaKey })
        assertFalse("NOT_FOR_ME title must not appear in Because You Loved", becauseRow.items.any { it.mediaKey == genreMatchNotForMe.mediaKey })

        // Verify empty match returns null so Home hides the row cleanly
        val noMatchRow = HybridRecommendationEngine.buildBecauseYouLovedRow(
            lovedReactions = db.contentReactionDao().getLovedSnapshot(),
            candidates = listOf(unrelatedComedy),
        )
        assertNull("Because You Loved should return null when no candidate matches", noMatchRow)
    }

    // 3. EWMA mirror health scoring, reliable HD > flaky 4K, 6-hour time decay, and clean labels
    @Test
    fun `EWMA mirror health prefers reliable 1080p over flaky 4K, decays over 6h, and formats clean server labels`(): Unit = runBlocking {
        val clockMs = AtomicLong(1_000_000L)
        val scorer = MirrorHealthScorer(
            mirrorHealthDao = db.mirrorHealthDao(),
            clock = { clockMs.get() },
            persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        // Flaky 4K host suffers pre-first-frame failures + high timeout
        scorer.recordPlaybackFailure("flaky4k.mirror.example", timeoutOrRttMs = 7_500L)
        scorer.recordPlaybackFailure("flaky4k.mirror.example", timeoutOrRttMs = 7_500L)

        // Reliable 1080p host succeeds cleanly with fast startup and zero rebuffers
        val reliableSnap = scorer.recordPlaybackSuccess(
            hostOrProvider = "reliablehd.mirror.example",
            startupRttMs = 600L,
            rebufferStalls = 0,
        )

        // Verify EWMA formula (alpha = 0.6) from neutral 0.5 -> 0.6*1.0 + 0.4*0.5 = 0.80
        assertEquals(0.80, reliableSnap.pfrScoreEwma, 0.001)
        assertEquals(0.80, reliableSnap.rebufferScoreEwma, 0.001)
        assertEquals(0.80, reliableSnap.rttScoreEwma, 0.001)
        assertEquals(0.80, reliableSnap.healthScore, 0.001)

        val flakyScore = scorer.effectiveHealthScore("flaky4k.mirror.example")
        val reliableScore = scorer.effectiveHealthScore("reliablehd.mirror.example")
        assertTrue("Reliable host ($reliableScore) must outrank flaky host ($flakyScore)", reliableScore > flakyScore)

        // Reliable 1080p mirror must automatically outrank flaky 4K mirror
        val flaky4kOption = StreamQualityOption(
            label = "4K",
            streamUrl = "https://flaky4k.mirror.example/movie_4k.m3u8",
            resolutionHeight = 2160,
        )
        val reliable1080pOption = StreamQualityOption(
            label = "1080p",
            streamUrl = "https://reliablehd.mirror.example/movie_1080p.m3u8",
            resolutionHeight = 1080,
        )
        val orderedMirrors = scorer.orderQualityMirrors(listOf(flaky4kOption, reliable1080pOption))
        assertEquals(
            "Reliable 1080p mirror should beat flaky 4K mirror",
            reliable1080pOption.streamUrl,
            orderedMirrors.first().streamUrl,
        )

        // StreamOrchestrator resolves using EWMA-ranked healthy provider & consumer-clean server labels
        val flakyProvider = FakeStreamProvider(
            providerId = "flaky4k.mirror.example",
            streamUrl = flaky4kOption.streamUrl,
            qualities = listOf(flaky4kOption),
        )
        val reliableProvider = FakeStreamProvider(
            providerId = "reliablehd.mirror.example",
            streamUrl = reliable1080pOption.streamUrl,
            qualities = listOf(flaky4kOption, reliable1080pOption),
        )
        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(flakyProvider, reliableProvider) },
            streamCacheDao = db.mediaStreamCacheDao(),
            moshi = moshi,
            mirrorHealthScorer = scorer,
            clock = { clockMs.get() },
        )

        val resolved = orchestrator.resolveStream(
            source = MediaSource.TMDB_MOVIE,
            exactId = "tt1375666",
            forceRefresh = true,
        )
        assertTrue(resolved is PlaybackResolutionResult.Success)
        val playback = (resolved as PlaybackResolutionResult.Success).playback
        assertEquals("reliablehd.mirror.example", playback.providerId)
        assertEquals(reliable1080pOption.streamUrl, playback.streamUrl)

        // Switch Server labels must stay consumer-clean (no EWMA numbers, ms, or raw domains)
        val statuses = orchestrator.getServerStatuses(activeProviderId = playback.providerId)
        assertEquals(2, statuses.size)
        statuses.forEach { status ->
            assertTrue("Label should follow Server N format: ${status.displayName}", status.displayName.startsWith("Server "))
            assertFalse("No raw URL or host in UI label: ${status.displayName}", status.displayName.contains("mirror.example"))
            assertFalse("No ping ms or EWMA decimals in UI label: ${status.displayName}", status.displayName.contains("ms") || status.displayName.contains("0."))
        }
        assertEquals("Server 1 • 1080p", MirrorHealthScorer.formatConsumerServerLabel(0, 1080))
        assertEquals("Server 2 • 720p", MirrorHealthScorer.formatConsumerServerLabel(1, 720))

        // 6-hour time decay smoothly pulls degraded host halfway back toward neutral 0.5
        val beforeDecay = scorer.effectiveHealthScore("flaky4k.mirror.example", nowMs = clockMs.get())
        val afterSixHours = scorer.effectiveHealthScore(
            "flaky4k.mirror.example",
            nowMs = clockMs.get() + MirrorHealthScorer.DECAY_HALF_LIFE_MS,
        )
        val expectedHalfway = 0.5 + (beforeDecay - 0.5) * 0.5
        assertTrue(
            "After 6h half-life, score ($afterSixHours) should decay halfway toward 0.5 ($expectedHalfway)",
            abs(afterSixHours - expectedHalfway) < 0.01,
        )
    }

    // 4. Category-separated audio/language preference memory (Movies/Series vs Anime Sub/Dub + Subtitles)
    @Test
    fun `DataStore remembers Movies-Series audio, Anime Sub-Dub, and Subtitle language separately`(): Unit = runBlocking {
        val settingsStore = SecureSettingsStore(context)

        settingsStore.saveMoviesSeriesAudioLanguage(AudioLanguagePreference.HINDI)
        settingsStore.saveAnimeAudioMode(AnimeAudioTrack.DUB)
        settingsStore.savePreferredSubtitleLanguage(SubtitleLanguagePreference.ENGLISH)

        assertEquals(AudioLanguagePreference.HINDI, settingsStore.getMoviesSeriesAudioLanguage())
        assertEquals(AudioLanguagePreference.HINDI, settingsStore.preferredAudioLanguage.first())
        assertEquals(AnimeAudioTrack.DUB, settingsStore.getAnimeAudioMode())
        assertEquals(SubtitleLanguagePreference.ENGLISH, settingsStore.preferredSubtitleLanguage.first())

        // Changing Anime mode back to SUB must NOT overwrite Movies/Series Hindi audio preference
        settingsStore.saveAnimeAudioMode(AnimeAudioTrack.SUB)
        assertEquals(AnimeAudioTrack.SUB, settingsStore.getAnimeAudioMode())
        assertEquals(
            "Changing Anime Sub/Dub must not affect Movies/Series audio language",
            AudioLanguagePreference.HINDI,
            settingsStore.getMoviesSeriesAudioLanguage(),
        )

        // Changing Movies/Series audio to Tamil must NOT affect Anime SUB mode
        settingsStore.saveMoviesSeriesAudioLanguage(AudioLanguagePreference.TAMIL)
        assertEquals(AudioLanguagePreference.TAMIL, settingsStore.getMoviesSeriesAudioLanguage())
        assertEquals(AnimeAudioTrack.SUB, settingsStore.getAnimeAudioMode())
    }

    // 5. Reset Recommendations & Non-Behavioral Family Mode
    @Test
    fun `Reset Recommendations clears reactions and telemetry while preserving My List, Watch History, and Downloads`(): Unit = runBlocking {
        val recRepo = RecommendationRepository(
            telemetryDao = db.telemetryEventDao(),
            libraryRepository = libraryRepository,
            contentReactionDao = db.contentReactionDao(),
            isFamilyModeProvider = { false },
        )

        val item = sampleMedia(id = "tt1375666", title = "Inception", subtitle = "Sci-Fi", language = "en")
        libraryRepository.toggleWatchlist(item)
        db.playbackHistoryDao().upsert(
            PlaybackHistoryEntity(
                mediaKey = item.mediaKey,
                exactId = item.exactId,
                source = item.source.name,
                title = item.title,
                subtitle = item.subtitle,
                posterUrl = null,
                backdropUrl = null,
                positionMs = 1_200_000L,
                durationMs = 8_880_000L,
                isLive = false,
                completed = false,
                lastWatchedAt = 5_000L,
            ),
        )
        db.offlineDownloadDao().upsert(
            OfflineDownloadEntity(
                downloadId = "dl_keep_1",
                mediaId = item.exactId,
                mediaType = "MOVIE",
                mediaSource = item.source.name,
                title = item.title,
                posterUrl = null,
                streamUrl = "https://cdn.example.com/movie.mp4",
                mimeType = "video/mp4",
                qualityLabel = "1080p",
                audioLanguage = "en",
                bytesDownloaded = 200_000L,
                totalBytes = 200_000L,
                status = "COMPLETED",
                createdAt = 1_000L,
            ),
        )
        recRepo.toggleReaction(
            mediaId = item.mediaKey,
            mediaType = "MOVIE",
            title = item.title,
            reaction = ContentReactionType.LOVE,
            genres = listOf("Sci-Fi"),
        )
        recRepo.recordCardDwell(item, dwellMs = 5_000L)

        assertEquals(1, db.contentReactionDao().getAllSnapshot().size)
        assertTrue(db.telemetryEventDao().getRecentEvents(0L).isNotEmpty())
        val initialVersion = recRepo.resetVersion.value

        // Trigger Reset Recommendations
        recRepo.resetRecommendations()

        assertTrue("Reactions must be cleared", db.contentReactionDao().getAllSnapshot().isEmpty())
        assertTrue("Telemetry events must be cleared", db.telemetryEventDao().getRecentEvents(0L).isEmpty())
        assertTrue("resetVersion should increment to trigger Home refresh", recRepo.resetVersion.value > initialVersion)

        // Verify My List, Watch History, and Offline Downloads remain completely intact
        assertEquals(1, db.watchlistDao().observeCount().first())
        assertEquals(1, db.playbackHistoryDao().observeCount().first())
        assertEquals(1, db.offlineDownloadDao().observeAll().first().size)
    }

    @Test
    fun `Family Mode pauses behavioral telemetry tracking and uses contextual baseline without Because You Loved`(): Unit = runBlocking {
        var familyModeEnabled = true
        val recRepo = RecommendationRepository(
            telemetryDao = db.telemetryEventDao(),
            libraryRepository = libraryRepository,
            contentReactionDao = db.contentReactionDao(),
            isFamilyModeProvider = { familyModeEnabled },
        )

        val sciFiHit = sampleMedia(id = "tt1", title = "Sci-Fi Seed", subtitle = "Sci-Fi", language = "en", rating = 7.5)
        val highRatedFamily = sampleMedia(id = "tt2", title = "Top Rated Family", subtitle = "Animation • Family", language = "en", rating = 9.2)
        val lowRatedSciFi = sampleMedia(id = "tt3", title = "Lower Sci-Fi", subtitle = "Sci-Fi", language = "en", rating = 6.0)

        // Save a LOVE reaction before testing Family Mode ranking
        recRepo.toggleReaction(
            mediaId = sciFiHit.mediaKey,
            mediaType = "MOVIE",
            title = sciFiHit.title,
            reaction = ContentReactionType.LOVE,
            genres = listOf("Sci-Fi"),
        )

        // While Family Mode is active, behavioral telemetry writes must be ignored
        recRepo.recordCardDwell(sciFiHit, dwellMs = 8_000L)
        recRepo.recordSearchRefinement("cyberpunk")
        recRepo.recordPlaybackOutcome(sciFiHit.mediaKey, "Sci-Fi", positionMs = 90_000L, durationMs = 100_000L)
        assertTrue(
            "Family Mode must write zero behavioral telemetry events",
            db.telemetryEventDao().getRecentEvents(0L).isEmpty(),
        )

        // Because You Loved must be suppressed in Family Mode
        val becauseRow = recRepo.buildBecauseYouLoved(listOf(sciFiHit, highRatedFamily, lowRatedSciFi))
        assertNull("Because You Loved must be hidden in Family Mode", becauseRow)

        // Ranking in Family Mode must fall back to contextual baseline (rating/popularity), not personal LOVE boost
        val familyRanked = recRepo.rankForHome(listOf(lowRatedSciFi, highRatedFamily))
        assertEquals(highRatedFamily.mediaKey, familyRanked.first().mediaKey)

        // Turning Family Mode off resumes telemetry recording
        familyModeEnabled = false
        recRepo.recordCardDwell(sciFiHit, dwellMs = 5_000L)
        assertEquals(1, db.telemetryEventDao().getRecentEvents(0L).size)
    }

    private fun sampleMedia(
        id: String,
        title: String,
        subtitle: String,
        language: String,
        rating: Double = 8.0,
    ): MediaItem = MediaItem(
        exactId = id,
        source = MediaSource.TMDB_MOVIE,
        title = title,
        subtitle = subtitle,
        overview = "$title overview",
        posterUrl = null,
        backdropUrl = null,
        year = "2024",
        rating = rating,
        durationSeconds = 7200L,
        originalLanguage = language,
    )

    private class FakeStreamProvider(
        override val providerId: String,
        private val streamUrl: String,
        private val qualities: List<StreamQualityOption>,
    ) : MediaStreamProvider {
        override suspend fun isConfigured(): Boolean = true

        override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
            resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

        override suspend fun resolveEpisodeStream(
            tmdbId: Long,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = resolveEpisodeByExactId(
            exactId = tmdbId.toString(),
            source = MediaSource.TMDB_TV,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        override suspend fun resolveMovieByExactId(
            exactId: String,
            source: MediaSource,
        ): PlaybackResolutionResult = PlaybackResolutionResult.Success(
            ResolvedPlayback(
                exactId = exactId,
                source = source,
                title = exactId,
                streamUrl = streamUrl,
                mimeType = "application/x-mpegURL",
                durationSeconds = 7200L,
                isLive = false,
                providerId = providerId,
                availableQualities = qualities,
            ),
        )

        override suspend fun resolveEpisodeByExactId(
            exactId: String,
            source: MediaSource,
            seasonNumber: Int,
            episodeNumber: Int,
        ): PlaybackResolutionResult = resolveMovieByExactId(exactId, source)
    }
}
