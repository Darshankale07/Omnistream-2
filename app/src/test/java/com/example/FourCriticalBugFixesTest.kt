package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.anime.data.remote.provider.AnimeStreamProvider
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.data.remote.provider.ProviderResult
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.ProviderHealthResult
import com.example.anime.domain.model.ProviderHealthStatus
import com.example.data.download.OfflineDownloadRepository
import com.example.data.local.OmniDatabase
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.dto.TmdbCollectionDetailsDto
import com.example.data.remote.dto.TmdbDetailsDto
import com.example.data.remote.dto.TmdbEpisodeDto
import com.example.data.remote.dto.TmdbPagedResponse
import com.example.data.remote.dto.TmdbSeasonDetailsDto
import com.example.data.remote.dto.TmdbSeasonSummaryDto
import com.example.data.remote.provider.MediaStreamProvider
import com.example.data.remote.provider.ProviderHealthCategory
import com.example.data.remote.provider.ProviderHealthDiagnosticsService
import com.example.data.remote.provider.ProviderStreamResolutionRow
import com.example.data.remote.provider.StreamCandidateVerifier
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.remote.provider.StreamProbeResult
import com.example.data.remote.provider.StreamResolutionDiagnosticReport
import com.example.data.repository.DeepMetadataHydrator
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.ResolvedPlayback
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FourCriticalBugFixesTest {

    private lateinit var database: OmniDatabase
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `StreamOrchestrator returns first verified stream immediately and cancels hung slow provider`() = runBlocking {
        val slowProviderCancelled = AtomicBoolean(false)

        val fastProvider = object : MediaStreamProvider {
            override val providerId: String = "fast_provider"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

            override suspend fun resolveEpisodeStream(
                tmdbId: Long,
                seasonNumber: Int,
                episodeNumber: Int,
            ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

            override suspend fun resolveMovieByExactId(
                exactId: String,
                source: MediaSource,
            ): PlaybackResolutionResult {
                delay(40)
                return PlaybackResolutionResult.Success(
                    ResolvedPlayback(
                        exactId = exactId,
                        source = source,
                        title = "The Matrix",
                        streamUrl = "https://cdn.fast.example/matrix/master.m3u8",
                        mimeType = "application/x-mpegURL",
                        durationSeconds = 8160L,
                        isLive = false,
                        providerId = providerId,
                    ),
                )
            }
        }

        val hungProvider = object : MediaStreamProvider {
            override val providerId: String = "hung_provider"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

            override suspend fun resolveEpisodeStream(
                tmdbId: Long,
                seasonNumber: Int,
                episodeNumber: Int,
            ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

            override suspend fun resolveMovieByExactId(
                exactId: String,
                source: MediaSource,
            ): PlaybackResolutionResult {
                try {
                    delay(30_000L)
                } catch (ce: CancellationException) {
                    slowProviderCancelled.set(true)
                    throw ce
                }
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            }
        }

        val verifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Verified(
                resolvedUrl = streamUrl,
                detectedMimeType = "application/x-mpegURL",
                latencyMs = 25L,
            )
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(hungProvider, fastProvider) },
            streamCacheDao = database.mediaStreamCacheDao(),
            moshi = moshi,
            streamVerifier = verifier,
            perProviderTimeoutMs = 2_000L,
            overallTimeoutMs = 5_000L,
        )

        val startedMs = System.currentTimeMillis()
        val result = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt0133093",
            forceRefresh = true,
        )
        val elapsedMs = System.currentTimeMillis() - startedMs

        assertTrue("Expected fast verified playback success", result is PlaybackResolutionResult.Success)
        assertEquals(
            "https://cdn.fast.example/matrix/master.m3u8",
            (result as PlaybackResolutionResult.Success).playback.streamUrl,
        )
        assertTrue(
            "Progressive first-verified-wins must return well before slow timeout (elapsed=${elapsedMs}ms)",
            elapsedMs < 1_800L,
        )
        assertTrue("Hung provider coroutine must be cancelled once fast provider wins", slowProviderCancelled.get())
    }

    @Test
    fun `StreamOrchestrator enforces hard overall timeout cap and never hangs forever when all providers stall`() = runBlocking {
        val stalledProvider = object : MediaStreamProvider {
            override val providerId: String = "stalled_provider"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun resolveMovieStream(tmdbId: Long): PlaybackResolutionResult =
                resolveMovieByExactId(tmdbId.toString(), MediaSource.TMDB_MOVIE)

            override suspend fun resolveEpisodeStream(
                tmdbId: Long,
                seasonNumber: Int,
                episodeNumber: Int,
            ): PlaybackResolutionResult = PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)

            override suspend fun resolveMovieByExactId(
                exactId: String,
                source: MediaSource,
            ): PlaybackResolutionResult {
                delay(30_000L)
                return PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM)
            }
        }

        val orchestrator = StreamOrchestrator(
            providersSupplier = { listOf(stalledProvider) },
            streamCacheDao = database.mediaStreamCacheDao(),
            moshi = moshi,
            perProviderTimeoutMs = 400L,
            overallTimeoutMs = 600L,
        )

        val startedMs = System.currentTimeMillis()
        val result = orchestrator.resolveStream(
            source = MediaSource.CINEMETA_MOVIE,
            exactId = "tt0133093",
            forceRefresh = true,
        )
        val elapsedMs = System.currentTimeMillis() - startedMs

        assertTrue("Stalled resolution must fail cleanly", result is PlaybackResolutionResult.Failure)
        assertTrue("Must complete under hard timeout cap (elapsed=${elapsedMs}ms)", elapsedMs < 2_000L)
    }

    @Test
    fun `FallbackAnimeStreamCoordinator returns first verified anime stream immediately without waiting on hung mirror`() = runBlocking {
        val slowCancelled = AtomicBoolean(false)

        val fastAnimeProvider = object : AnimeStreamProvider {
            override val providerId: String = "fast_anime"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun getEpisodes(anilistId: Int, audioTrack: AnimeAudioTrack) =
                ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)

            override suspend fun getEpisodeStream(
                anilistId: Int,
                episodeNumber: Int,
                episodeId: String,
                audioTrack: AnimeAudioTrack,
            ): ProviderResult<AnimeResolvedStream> {
                delay(30)
                return ProviderResult.Success(
                    AnimeResolvedStream(
                        anilistId = anilistId,
                        episodeNumber = episodeNumber,
                        episodeId = episodeId,
                        audioTrack = audioTrack,
                        providerId = providerId,
                        primaryUrl = "https://cdn.fastanime.example/ep1/master.m3u8",
                        sources = listOf(AnimeStreamQualitySource("https://cdn.fastanime.example/ep1/master.m3u8", "1080p", true)),
                    ),
                )
            }

            override suspend fun testConnection(overrideBaseUrl: String?) =
                ProviderHealthResult(providerId, true, 20L, ProviderHealthStatus.CONNECTED)
        }

        val hungAnimeProvider = object : AnimeStreamProvider {
            override val providerId: String = "hung_anime"
            override suspend fun isConfigured(): Boolean = true
            override suspend fun getEpisodes(anilistId: Int, audioTrack: AnimeAudioTrack) =
                ProviderResult.Failure(providerId, AnimeErrorReason.NOT_FOUND)

            override suspend fun getEpisodeStream(
                anilistId: Int,
                episodeNumber: Int,
                episodeId: String,
                audioTrack: AnimeAudioTrack,
            ): ProviderResult<AnimeResolvedStream> {
                try {
                    delay(20_000L)
                } catch (ce: CancellationException) {
                    slowCancelled.set(true)
                    throw ce
                }
                return ProviderResult.Failure(providerId, AnimeErrorReason.NO_PLAYABLE_STREAM)
            }

            override suspend fun testConnection(overrideBaseUrl: String?) =
                ProviderHealthResult(providerId, false, 0L, ProviderHealthStatus.UNREACHABLE)
        }

        val verifier = object : StreamCandidateVerifier {
            override suspend fun verify(
                streamUrl: String,
                headers: Map<String, String>,
                expectedDurationSeconds: Long?,
                isLive: Boolean,
            ): StreamProbeResult = StreamProbeResult.Verified(
                resolvedUrl = streamUrl,
                detectedMimeType = "application/x-mpegURL",
                latencyMs = 20L,
            )
        }

        val coordinator = FallbackAnimeStreamCoordinator(
            providersSupplier = { listOf(hungAnimeProvider, fastAnimeProvider) },
            streamCacheDao = database.animeStreamCacheDao(),
            moshi = moshi,
            streamVerifier = verifier,
            perProviderTimeoutMs = 2_000L,
            overallTimeoutMs = 5_000L,
        )

        val startedMs = System.currentTimeMillis()
        val res = coordinator.getEpisodeStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "tt0388629:1:1",
            audioTrack = AnimeAudioTrack.SUB,
            forceRefresh = true,
        )
        val elapsedMs = System.currentTimeMillis() - startedMs

        assertTrue("Expected fast anime stream success", res is AnimeServiceResult.Success<*>)
        assertTrue("Must return quickly without waiting for hung mirror (elapsed=${elapsedMs}ms)", elapsedMs < 1_800L)
        assertTrue("Hung mirror must be cancelled", slowCancelled.get())
    }

    @Test
    fun `DeepMetadataHydrator hydrates real multi-season One Piece episodes from TMDB and supports on-demand Season 2 switch`() = runBlocking {
        val fakeTmdbApi = object : TmdbApi {
            override suspend fun getTrendingAll(includeAdult: Boolean, page: Int) = TmdbPagedResponse()
            override suspend fun getPopularMovies(includeAdult: Boolean, page: Int) = TmdbPagedResponse()
            override suspend fun discoverMovies(originalLanguage: String?, genres: String?, sortBy: String, includeAdult: Boolean, page: Int) = TmdbPagedResponse()
            override suspend fun discoverTv(originalLanguage: String?, genres: String?, sortBy: String, includeAdult: Boolean, page: Int) = TmdbPagedResponse()
            override suspend fun searchMovies(query: String, includeAdult: Boolean, page: Int) = TmdbPagedResponse()
            override suspend fun searchTv(query: String, includeAdult: Boolean, page: Int) = TmdbPagedResponse()
            override suspend fun getMovieDetails(movieId: Long, appendToResponse: String, includeAdult: Boolean) = TmdbDetailsDto(id = movieId)
            override suspend fun getCollectionDetails(collectionId: Long, includeAdult: Boolean) = TmdbCollectionDetailsDto(id = collectionId, name = "")

            override suspend fun getTvDetails(tvId: Long, appendToResponse: String, includeAdult: Boolean): TmdbDetailsDto =
                TmdbDetailsDto(
                    id = tvId,
                    name = "One Piece",
                    seasons = listOf(
                        TmdbSeasonSummaryDto(id = 0, name = "Specials", seasonNumber = 0, episodeCount = 5),
                        TmdbSeasonSummaryDto(id = 1, name = "East Blue", seasonNumber = 1, episodeCount = 61, airDate = "1999-10-20"),
                        TmdbSeasonSummaryDto(id = 2, name = "Entering into the Grand Line", seasonNumber = 2, episodeCount = 16, airDate = "2001-03-21"),
                    ),
                )

            override suspend fun getTvSeasonDetails(tvId: Long, seasonNumber: Int, includeAdult: Boolean): TmdbSeasonDetailsDto =
                when (seasonNumber) {
                    1 -> TmdbSeasonDetailsDto(
                        id = 1,
                        name = "East Blue",
                        seasonNumber = 1,
                        episodes = listOf(
                            TmdbEpisodeDto(
                                id = 101,
                                name = "I'm Luffy! The Man Who's Gonna Be King of the Pirates!",
                                overview = "Monkey D. Luffy sets sail to find the One Piece.",
                                episodeNumber = 1,
                                seasonNumber = 1,
                                runtime = 25,
                                airDate = "1999-10-20",
                                stillPath = "/op_s1_e1.jpg",
                            ),
                        ),
                    )
                    2 -> TmdbSeasonDetailsDto(
                        id = 2,
                        name = "Entering into the Grand Line",
                        seasonNumber = 2,
                        episodes = listOf(
                            TmdbEpisodeDto(
                                id = 201,
                                name = "The First Line of Defense? The Giant Whale Laboon Appears!",
                                overview = "The Straw Hats enter Reverse Mountain and meet Laboon.",
                                episodeNumber = 1,
                                seasonNumber = 2,
                                runtime = 24,
                                airDate = "2001-03-21",
                                stillPath = "/op_s2_e1.jpg",
                            ),
                        ),
                    )
                    else -> TmdbSeasonDetailsDto(seasonNumber = seasonNumber)
                }
        }

        val hydrator = DeepMetadataHydrator(
            httpClient = OkHttpClient(),
            moshi = moshi,
            tmdbApi = fakeTmdbApi,
            isTmdbConfigured = { true },
        )

        val hydrated = hydrator.hydrateAnimeSeasons(
            anilistId = 21,
            malId = 21,
            title = "One Piece",
        )
        assertNotNull("Expected One Piece multi-season hydration", hydrated)
        assertEquals("tmdb", hydrated!!.source)
        assertEquals(listOf(1, 2), hydrated.seasons.map { it.seasonNumber })
        assertEquals("East Blue", hydrated.seasons[0].name)

        val s1Eps = hydrated.episodesBySeason[1].orEmpty()
        assertEquals(1, s1Eps.size)
        assertEquals("I'm Luffy! The Man Who's Gonna Be King of the Pirates!", s1Eps[0].title)
        assertEquals("Monkey D. Luffy sets sail to find the One Piece.", s1Eps[0].overview)
        assertEquals("1999-10-20", s1Eps[0].airDate)
        assertEquals(25, s1Eps[0].runtimeMinutes)
        assertEquals("tt0388629:1:1", s1Eps[0].episodeId)

        val s2Eps = hydrator.hydrateAnimeSeasonEpisodes(
            tmdbId = hydrated.tmdbId,
            imdbId = hydrated.imdbId,
            anilistId = 21,
            seasonNumber = 2,
        )
        assertEquals(1, s2Eps.size)
        assertEquals("The First Line of Defense? The Giant Whale Laboon Appears!", s2Eps[0].title)
        assertEquals("tt0388629:2:1", s2Eps[0].episodeId)
    }

    @Test
    fun `ProviderHealthDiagnostics classifies OK Timeout 403 JS Error 0 results badges and formats clipboard log`() {
        val rows = listOf(
            ProviderStreamResolutionRow(
                providerId = "js_vidsrc",
                providerName = "VidSrc (JS • cb-providers)",
                category = ProviderHealthCategory.JS_PLUGIN_REPO,
                queriedTargets = listOf("movie/tmdb:603"),
                rawCandidatesCount = 3,
                verifiedPlayableCount = 2,
                latencyMs = 420L,
                sampleStreamSummary = "2 playable (420ms)",
            ),
            ProviderStreamResolutionRow(
                providerId = "js_slow",
                providerName = "SlowMirror (JS • hindi-nuvio)",
                category = ProviderHealthCategory.JS_PLUGIN_REPO,
                queriedTargets = listOf("movie/tmdb:603"),
                rawCandidatesCount = 0,
                verifiedPlayableCount = 0,
                latencyMs = 6000L,
                failureReason = "Timed out after 6000ms",
            ),
            ProviderStreamResolutionRow(
                providerId = "addon_cf",
                providerName = "WebStreamr",
                category = ProviderHealthCategory.STREMIO_ADDON,
                queriedTargets = listOf("movie/tt0133093"),
                rawCandidatesCount = 0,
                verifiedPlayableCount = 0,
                latencyMs = 190L,
                failureReason = "HTTP 403 Forbidden (Cloudflare)",
            ),
            ProviderStreamResolutionRow(
                providerId = "js_broken",
                providerName = "BrokenScript (JS • cb-providers)",
                category = ProviderHealthCategory.JS_PLUGIN_REPO,
                queriedTargets = listOf("movie/tmdb:603"),
                rawCandidatesCount = 0,
                verifiedPlayableCount = 0,
                latencyMs = 55L,
                failureReason = "JS runtime error: ReferenceError: foo is not defined",
            ),
            ProviderStreamResolutionRow(
                providerId = "addon_empty",
                providerName = "DesiFlix",
                category = ProviderHealthCategory.STREMIO_ADDON,
                queriedTargets = listOf("movie/tt0133093"),
                rawCandidatesCount = 0,
                verifiedPlayableCount = 0,
                latencyMs = 310L,
                failureReason = "0 playable stream URLs returned",
            ),
        )

        assertEquals("OK", rows[0].statusBadge)
        assertEquals("Timeout", rows[1].statusBadge)
        assertEquals("403", rows[2].statusBadge)
        assertEquals("JS Error", rows[3].statusBadge)
        assertEquals("0 results", rows[4].statusBadge)

        val report = StreamResolutionDiagnosticReport(
            testQuerySummary = "The Matrix (tt0133093)",
            testedAtMs = 1_700_000_000_000L,
            rows = rows,
        )
        val logText = ProviderHealthDiagnosticsService.formatFullDiagnosticLog(
            healthReport = null,
            streamReport = report,
        )
        assertTrue(logText.contains("[OK] VidSrc (JS • cb-providers) (420ms)"))
        assertTrue(logText.contains("[Timeout] SlowMirror"))
        assertTrue(logText.contains("[403] WebStreamr"))
        assertTrue(logText.contains("[JS Error] BrokenScript"))
        assertTrue(logText.contains("[0 results] DesiFlix"))
    }

    @Test
    fun `OfflineDownloadRepository never fabricates 1080p or Hindi Dub labels when stream metadata is unconfirmed`() {
        val stream = AnimeResolvedStream(
            anilistId = 21,
            episodeNumber = 1,
            episodeId = "tt0388629:1:1",
            audioTrack = AnimeAudioTrack.SUB,
            providerId = "js_test",
            primaryUrl = "https://cdn.example.com/onepiece/s1e1.m3u8",
            sources = listOf(
                AnimeStreamQualitySource(
                    url = "https://cdn.example.com/onepiece/s1e1.m3u8",
                    quality = "auto",
                    isM3u8 = true,
                ),
            ),
        )
        val options = OfflineDownloadRepository.buildOptionsFromAnimeStream(
            stream = stream,
            animeTitle = "One Piece",
            episodeTitle = "I'm Luffy!",
            posterUrl = null,
            audioTrack = AnimeAudioTrack.SUB,
        )

        assertEquals(listOf("Auto (Original)"), options.qualities.map { it.label })
        assertEquals(listOf("Original Audio"), options.audioChoices.map { it.label })
        assertFalse(options.qualities.any { it.label.contains("1080p") || it.label.contains("Data Saver") })
        assertFalse(options.audioChoices.any { it.label.contains("Hindi", ignoreCase = true) })
    }
}
