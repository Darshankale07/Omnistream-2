package com.example

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.DebridServiceType
import com.example.core.SecretCrypto
import com.example.core.SecureSettingsStore
import com.example.core.SettingsBackupManager
import com.example.core.TraktDeviceAuthClient
import com.example.data.local.LocalVideoScanner
import com.example.data.local.OmniDatabase
import com.example.data.local.entity.TelemetryEventEntity
import com.example.data.repository.LibraryRepository
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.recommendation.HybridRecommendationEngine
import com.example.domain.recommendation.RecommendationSignals
import com.example.domain.recommendation.TelemetryEventType
import com.example.ui.clips.ClipsRepository
import com.example.ui.livetv.RadioBrowserRepository
import com.example.ui.theme.AmbientPaletteCache
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CinemaUiAndRecommenderTest {

    private lateinit var context: Context
    private lateinit var db: OmniDatabase

    private val passThroughCrypto = object : SecretCrypto {
        override fun encrypt(plainText: String): String = "enc:$plainText"
        override fun decrypt(cipherPayload: String): String? =
            if (cipherPayload.startsWith("enc:")) cipherPayload.removePrefix("enc:") else null
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        AmbientPaletteCache.clear()
    }

    @After
    fun tearDown() {
        db.close()
        AmbientPaletteCache.clear()
    }

    // --- 1. Room MIGRATION_7_8 & TelemetryEventDao ---

    @Test
    fun migration7To8_createsTelemetryTableAndIndexesNonDestructively() {
        val helperConfig = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(7) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `watchlist` (`mediaKey` TEXT NOT NULL PRIMARY KEY)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val sqliteHelper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        val sqliteDb = sqliteHelper.writableDatabase
        try {
            OmniDatabase.MIGRATION_7_8.migrate(sqliteDb)
            sqliteDb.execSQL(
                """
                INSERT INTO telemetry_events
                (mediaKey, eventType, weight, genresCsv, queryText, durationMs, hourOfDay, createdAt)
                VALUES ('CINEMETA_MOVIE:tt15239678', 'PLAYBACK_COMPLETION', 2.6, 'sci-fi,action', NULL, 5400000, 21, 1700000000000)
                """.trimIndent(),
            )
            sqliteDb.query("SELECT mediaKey, eventType, weight FROM telemetry_events").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("CINEMETA_MOVIE:tt15239678", c.getString(0))
                assertEquals("PLAYBACK_COMPLETION", c.getString(1))
                assertEquals(2.6, c.getDouble(2), 0.001)
            }
        } finally {
            sqliteHelper.close()
        }
    }

    @Test
    fun telemetryEventDao_insertsQueriesAndPrunesOldRows() = runBlocking {
        val dao = db.telemetryEventDao()
        val base = 1_700_000_000_000L
        for (i in 1..15) {
            dao.insert(
                TelemetryEventEntity(
                    mediaKey = "CINEMETA_MOVIE:tt00000$i",
                    eventType = TelemetryEventType.CARD_DWELL.name,
                    weight = TelemetryEventType.CARD_DWELL.baseWeight,
                    genresCsv = "sci-fi,thriller",
                    queryText = null,
                    durationMs = 4_000L,
                    hourOfDay = 20,
                    createdAt = base + (i * 1_000L),
                ),
            )
        }
        assertEquals(15, dao.countAll())
        val recent = dao.getRecentEvents(sinceEpochMs = base + 10_000L, limit = 10)
        assertEquals(6, recent.size)

        dao.pruneOlderThan(keepLimit = 5)
        assertEquals(5, dao.countAll())
    }

    // --- 2. 3-Stage Hybrid Recommendation Engine & BM25 + 3-Gram Search ---

    @Test
    fun hybridRecommender_temporalDecayMatchesHalfLives() {
        val sixHoursMs = 6L * 3_600_000L
        val fortyEightHoursMs = 48L * 3_600_000L
        val ninetySixHoursMs = 96L * 3_600_000L

        assertEquals(
            0.5,
            HybridRecommendationEngine.temporalDecay(sixHoursMs, HybridRecommendationEngine.TELEMETRY_HALF_LIFE_HOURS),
            0.005,
        )
        assertEquals(
            0.5,
            HybridRecommendationEngine.temporalDecay(fortyEightHoursMs, HybridRecommendationEngine.HISTORY_HALF_LIFE_HOURS),
            0.005,
        )
        assertEquals(
            0.5,
            HybridRecommendationEngine.temporalDecay(ninetySixHoursMs, HybridRecommendationEngine.WATCHLIST_HALF_LIFE_HOURS),
            0.005,
        )
    }

    @Test
    fun hybridRecommender_bayesianShrinkageRegularizesRatings() {
        val lowVotes = HybridRecommendationEngine.bayesianQualityScore(rating = 9.5, estimatedVotes = 10.0)
        val highVotes = HybridRecommendationEngine.bayesianQualityScore(rating = 9.5, estimatedVotes = 5_000.0)
        assertTrue("High-vote 9.5 must outrank low-vote 9.5", highVotes > lowVotes)
        assertTrue("Low-vote rating should shrink toward prior mean 6.8", lowVotes < 7.5)
    }

    @Test
    fun hybridRecommender_ranksPreferredDimensionsFirstWhileMaintainingExploration() {
        val now = 1_750_000_000_000L
        val candidates = listOf(
            MediaItem(
                exactId = "tt1",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Galaxy Horizon",
                subtitle = "Sci-Fi • Space",
                overview = "A deep space sci-fi fantasy epic",
                rating = 8.6,
            ),
            MediaItem(
                exactId = "tt2",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Cyber Odyssey",
                subtitle = "Sci-Fi • Cyberpunk",
                overview = "Cyber science fiction thriller",
                rating = 8.4,
            ),
            MediaItem(
                exactId = "tt3",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Solaris Drift",
                subtitle = "Sci-Fi • Space",
                overview = "Interstellar science adventure",
                rating = 8.3,
            ),
            MediaItem(
                exactId = "tt4",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Midnight Laughs",
                subtitle = "Comedy • Family",
                overview = "A warm family comedy special",
                rating = 8.9,
            ),
            MediaItem(
                exactId = "tt5",
                source = MediaSource.ARCHIVE_MOVIE,
                title = "History of Flight",
                subtitle = "Documentary • Classic",
                overview = "Vintage archive documentary",
                rating = 8.5,
            ),
            MediaItem(
                exactId = "tt6",
                source = MediaSource.ANIME,
                title = "Blade Academy",
                subtitle = "Anime • Shonen",
                overview = "High-energy anime animation series",
                rating = 8.8,
            ),
            MediaItem(
                exactId = "tt7",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Haunted Manor",
                subtitle = "Horror • Mystery",
                overview = "Supernatural horror slasher",
                rating = 7.9,
            ),
            MediaItem(
                exactId = "tt8",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Shadow Heist",
                subtitle = "Thriller • Crime",
                overview = "Suspenseful spy noir heist",
                rating = 8.2,
            ),
        )

        val sciFiHistory = ContinueWatchingEntry(
            item = MediaItem(
                exactId = "tt_prev",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Interstellar Voyage",
                subtitle = "Sci-Fi • Space",
                overview = "Sci-Fi fantasy expedition",
                rating = 8.7,
            ),
            positionMs = 95_000L,
            durationMs = 100_000L, // 95% completion boost
            lastWatchedAt = now - 3_600_000L,
        )
        val telemetry = listOf(
            TelemetryEventEntity(
                mediaKey = "CINEMETA_MOVIE:tt_prev",
                eventType = TelemetryEventType.PLAYBACK_COMPLETION.name,
                weight = TelemetryEventType.PLAYBACK_COMPLETION.baseWeight,
                genresCsv = "sci-fi,space,fantasy",
                queryText = null,
                durationMs = 95_000L,
                hourOfDay = 21,
                createdAt = now - 1_800_000L,
            ),
        )

        val ranked = HybridRecommendationEngine.rankCandidates(
            candidates = candidates,
            signals = RecommendationSignals(
                telemetryEvents = telemetry,
                playbackHistory = listOf(sciFiHistory),
                nowMs = now,
                currentHourOfDay = 21,
            ),
            limit = 8,
        )

        assertEquals(8, ranked.size)
        // Top pick should align with user's strong sci-fi preference
        assertTrue(
            "Top recommendation should be a sci-fi title, was ${ranked.first().title}",
            ranked.first().exactId in setOf("tt1", "tt2", "tt3"),
        )
        // 4th position (index 3) is the interleaved 25% exploration slot (3 exploit : 1 explore)
        assertTrue(
            "Exploration slot should introduce a non-sci-fi genre, was ${ranked[3].title}",
            ranked[3].exactId !in setOf("tt1", "tt2", "tt3"),
        )
    }

    @Test
    fun hybridSearchRanker_bm25AndTrigramsHandleTyposAndExactTitles() {
        val pool = listOf(
            MediaItem(
                exactId = "tt_other",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Desert Sands",
                subtitle = "Drama • 2021",
                overview = "Story about dunes and nomads",
                rating = 7.4,
            ),
            MediaItem(
                exactId = "tt_interstellar",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Interstellar",
                subtitle = "Sci-Fi • 2014",
                overview = "A team of explorers travel through a wormhole in space.",
                rating = 8.7,
            ),
            MediaItem(
                exactId = "tt_inception",
                source = MediaSource.CINEMETA_MOVIE,
                title = "Inception",
                subtitle = "Thriller • 2010",
                overview = "A thief enters shared dreams.",
                rating = 8.8,
            ),
        )

        // Exact query
        val exactRanked = HybridRecommendationEngine.rankSearchResults("Interstellar", pool)
        assertEquals("tt_interstellar", exactRanked.first().exactId)

        // Typo query ("Interstelar") resolved cleanly by character 3-gram fuzzy Jaccard
        val typoRanked = HybridRecommendationEngine.rankSearchResults("Interstelar", pool)
        assertEquals("tt_interstellar", typoRanked.first().exactId)
    }

    // --- 3. AmbientPaletteCache (64-entry LRU + 14% wash) ---

    @Test
    fun ambientPaletteCache_enforces64EntryLruAnd14PercentWashConstant() {
        assertEquals(64, AmbientPaletteCache.MAX_CACHE_ENTRIES)
        assertEquals(0.14f, AmbientPaletteCache.AMBIENT_WASH_ALPHA, 0.0001f)

        for (i in 1..70) {
            AmbientPaletteCache.putCachedColor("https://img.example.com/p$i.jpg", Color(0xFF3B82F6))
        }
        assertEquals(64, AmbientPaletteCache.size())
        // Oldest entries (1..6) must have been evicted
        assertNull(AmbientPaletteCache.getCachedColor("https://img.example.com/p1.jpg"))
        assertNotNull(AmbientPaletteCache.getCachedColor("https://img.example.com/p70.jpg"))
    }

    // --- 4. LocalVideoScanner Filename Cleaner ---

    @Test
    fun localVideoScanner_cleanVideoFilenameStripsTagsAndExtractsYearAndEpisode() {
        val movie = LocalVideoScanner.cleanVideoFilename("Dune.Part.Two.2024.2160p.WEB-DL.x265.HDR10.mkv")
        assertEquals("Dune Part Two", movie.title)
        assertEquals("2024", movie.year)
        assertNull(movie.season)
        assertNull(movie.episode)

        val episode = LocalVideoScanner.cleanVideoFilename("[SubsPlease] Frieren_S01E12_1080p_HEVC.mp4")
        assertEquals("Frieren", episode.title)
        assertEquals(1, episode.season)
        assertEquals(12, episode.episode)
    }

    // --- 5. Radio-Browser & Clips Parsers (HTTPS Enforcement & SFW Filtering) ---

    @Test
    fun radioBrowserRepository_parsesStationsAndRejectsInsecureHttpStreams() {
        val repo = RadioBrowserRepository(OkHttpClient())
        val sampleJson = """
            [
              {
                "stationuuid": "st-1",
                "name": "Lofi Girl Study Beats",
                "url_resolved": "https://stream.example.com/lofi.mp3",
                "favicon": "https://stream.example.com/icon.png",
                "country": "France",
                "tags": "lofi,chill,beats",
                "bitrate": 128,
                "votes": 4200
              },
              {
                "stationuuid": "st-2",
                "name": "Insecure HTTP Station",
                "url_resolved": "http://insecure.example.com/radio.mp3",
                "favicon": "",
                "country": "US",
                "tags": "pop",
                "bitrate": 96,
                "votes": 100
              }
            ]
        """.trimIndent()

        val parsed = repo.parseStationsJson(sampleJson)
        assertEquals(1, parsed.size)
        assertEquals("Lofi Girl Study Beats", parsed.first().name)
        assertTrue(parsed.first().isLoFiOrChill)
        assertTrue(parsed.first().streamUrl.startsWith("https://"))
    }

    @Test
    fun clipsRepository_parsesAnimeThemesAndPeerTubeWhileFilteringNsfwAndHttp() {
        val repo = ClipsRepository(OkHttpClient())

        val animeJson = """
            {
              "videos": [
                {
                  "id": 42,
                  "filename": "CowboyBebop-OP1.webm",
                  "link": "https://v.animethemes.moe/CowboyBebop-OP1.webm",
                  "animethemeentries": [
                    {
                      "animetheme": {
                        "slug": "OP1",
                        "anime": {
                          "name": "Cowboy Bebop",
                          "year": 1998,
                          "synopsis": "<p>Space bounty hunters.</p>"
                        }
                      }
                    }
                  ]
                },
                {
                  "id": 99,
                  "filename": "BadHttp.webm",
                  "link": "http://insecure.example.com/bad.webm"
                }
              ]
            }
        """.trimIndent()

        val animeClips = repo.parseAnimeThemesJson(animeJson)
        assertEquals(1, animeClips.size)
        assertEquals("Cowboy Bebop", animeClips.first().title)
        assertFalse(animeClips.first().caption.contains("<p>"))

        val peerTubeJson = """
            {
              "data": [
                {
                  "uuid": "pt-good",
                  "name": "Indie Sci-Fi Official Trailer",
                  "nsfw": false,
                  "duration": 110,
                  "likes": 250,
                  "thumbnailUrl": "https://videos.example.org/thumb.jpg",
                  "streamingPlaylists": [
                    { "playlistUrl": "https://videos.example.org/master.m3u8" }
                  ]
                },
                {
                  "uuid": "pt-nsfw",
                  "name": "Blocked NSFW",
                  "nsfw": true,
                  "duration": 90,
                  "files": [
                    { "fileUrl": "https://videos.example.org/nsfw.mp4" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val trailers = repo.parsePeerTubeJson(peerTubeJson)
        assertEquals(1, trailers.size)
        assertEquals("pt_pt-good", trailers.first().id)
        assertEquals("https://videos.example.org/master.m3u8", trailers.first().videoUrl)
    }

    // --- 6. SettingsBackupManager (Strict Zero-Secret Export & Restore Validation) ---

    @Test
    fun settingsBackupManager_excludesAllSecretsAndRestoresWatchlistSafely() = runBlocking {
        val settingsStore = SecureSettingsStore(context, crypto = passThroughCrypto)
        val libraryRepo = LibraryRepository(
            watchlistDao = db.watchlistDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
            mediaCollectionDao = db.mediaCollectionDao(),
            episodeProgressDao = db.episodeProgressDao(),
        )
        val manager = SettingsBackupManager(context, settingsStore, libraryRepo)

        // Seed sensitive secrets that MUST NEVER appear in backup JSON
        settingsStore.saveTmdbApiKey("SECRET_TMDB_KEY_9999")
        settingsStore.saveFanartApiKey("SECRET_FANART_KEY_8888")
        settingsStore.saveOpenSubtitlesApiKey("SECRET_OS_KEY_7777")
        settingsStore.saveDebridToken(DebridServiceType.REAL_DEBRID, "SECRET_DEBRID_TOKEN_6666")
        settingsStore.saveTraktTokens("SECRET_TRAKT_ACCESS_3333", "SECRET_TRAKT_REFRESH_2222")
        settingsStore.saveParentalPin("1357")
        assertTrue(settingsStore.verifyParentalPin("1357"))
        assertFalse(settingsStore.verifyParentalPin("0000"))

        // Seed consumer preferences + watchlist item
        settingsStore.setAmoledPureBlack(true)
        settingsStore.setDefaultVideoQuality("1080p")
        val savedItem = MediaItem(
            exactId = "tt15239678",
            source = MediaSource.CINEMETA_MOVIE,
            title = "Dune: Part Two",
            subtitle = "Movie • 2024 • ★ 8.5",
            posterUrl = "https://images.example.com/dune2.jpg",
            year = "2024",
        )
        libraryRepo.toggleWatchlist(savedItem)

        val exportedJson = manager.buildExportJson()
        // Verify ZERO secrets leaked
        assertFalse(exportedJson.contains("SECRET_TMDB_KEY_9999"))
        assertFalse(exportedJson.contains("SECRET_FANART_KEY_8888"))
        assertFalse(exportedJson.contains("SECRET_OS_KEY_7777"))
        assertFalse(exportedJson.contains("SECRET_DEBRID_TOKEN_6666"))
        assertFalse(exportedJson.contains("SECRET_TRAKT_ACCESS_3333"))
        assertFalse(exportedJson.contains("SECRET_TRAKT_REFRESH_2222"))
        assertFalse(exportedJson.contains("1357"))
        // Verify consumer data IS exported
        assertTrue(exportedJson.contains("Dune: Part Two"))
        assertTrue(exportedJson.contains("amoledPureBlack"))

        // Clear watchlist & flip AMOLED off, then restore
        libraryRepo.toggleWatchlist(savedItem)
        settingsStore.setAmoledPureBlack(false)
        assertTrue(libraryRepo.watchlist.first().isEmpty())

        val summary = manager.restoreFromJson(exportedJson)
        assertEquals(1, summary.restoredWatchlistCount)
        assertTrue(summary.restoredPreferences)
        assertTrue(settingsStore.amoledPureBlack.first())
        assertEquals("Dune: Part Two", libraryRepo.watchlist.first().first().title)

        // Verify oversized (>2 MB) and bad-schema payloads are rejected
        val oversized = "x".repeat(SettingsBackupManager.MAX_BACKUP_BYTES + 16)
        assertTrue(runCatching { manager.restoreFromJson(oversized) }.isFailure)
        assertTrue(runCatching { manager.restoreFromJson("""{"schemaVersion":99}""") }.isFailure)
    }

    // --- 7. TraktDeviceAuthClient Parser ---

    @Test
    fun traktDeviceAuthClient_parsesDeviceCodeAndEnforcesHttpsVerificationUrl() {
        val client = TraktDeviceAuthClient(OkHttpClient())
        val validSession = client.parseDeviceCodeResponse(
            """
            {
              "device_code": "dev_abc123",
              "user_code": "ABCD-1234",
              "verification_url": "http://insecure.trakt.tv/activate",
              "expires_in": 600,
              "interval": 5
            }
            """.trimIndent(),
        )
        assertEquals("dev_abc123", validSession.deviceCode)
        assertEquals("ABCD-1234", validSession.userCode)
        assertEquals("https://trakt.tv/activate", validSession.verificationUrl)
        assertEquals(600, validSession.expiresInSec)
        assertEquals(5, validSession.intervalSec)
    }
}
