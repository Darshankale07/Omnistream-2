package com.example

import com.example.anime.data.remote.config.RemoteProviderConfigRepository
import com.example.data.remote.SafeFallbackDns
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.dto.ArchiveFileDto
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.subtitles.SkipSegmentType
import com.example.data.remote.subtitles.SkipSegmentsRepository
import com.example.data.repository.DeepMetadataHydrator
import com.example.data.repository.ProgressiveSearchEngine
import com.example.data.repository.ProgressiveSearchSource
import com.example.data.repository.SearchCategory
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.resolver.PlaybackResolver
import com.example.ui.player.CodecSessionPriority
import com.example.ui.player.OmniCodecResourceCoordinator
import com.example.ui.player.OmniPlaybackLoadProfile
import com.example.ui.player.PlaybackMediaRoute
import com.example.ui.player.PlaybackMediaRouter
import com.example.ui.player.resolveOmniLoadControlSpec
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException

class OmniStreamCoreUpgradeTest {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    // --- 1. Progressive channelFlow Search & Deduplication ---

    @Test
    fun progressiveSearch_emitsFastEnginesImmediately_deduplicatesAndRespectsTimeouts() = runBlocking {
        val fastImdb = ProgressiveSearchSource("fast_imdb") { _, _ ->
            listOf(
                MediaItem(
                    exactId = "tt0133093",
                    source = MediaSource.CINEMETA_MOVIE,
                    title = "The Matrix",
                    year = "1999",
                    posterUrl = null,
                    rating = null,
                ),
            )
        }
        val midCinemeta = ProgressiveSearchSource("mid_cinemeta") { _, _ ->
            delay(40L)
            listOf(
                // Duplicate IMDb ID with richer metadata (poster + rating)
                MediaItem(
                    exactId = "tt0133093",
                    source = MediaSource.CINEMETA_MOVIE,
                    title = "The Matrix",
                    year = "1999",
                    posterUrl = "https://images.example.com/matrix.jpg",
                    rating = 8.7,
                    overview = "A computer hacker learns about the true nature of reality.",
                ),
                MediaItem(
                    exactId = "tt0234215",
                    source = MediaSource.CINEMETA_MOVIE,
                    title = "The Matrix Reloaded",
                    year = "2003",
                ),
            )
        }
        val stalledEngine = ProgressiveSearchSource("stalled_engine") { _, _ ->
            delay(5_000L) // Exceeds perSourceTimeoutMs
            listOf(
                MediaItem(
                    exactId = "tt9999999",
                    source = MediaSource.CINEMETA_MOVIE,
                    title = "Never Reached",
                    year = "2025",
                ),
            )
        }
        val failingEngine = ProgressiveSearchSource("failing_engine") { _, _ ->
            throw IOException("Simulated engine failure")
        }

        val engine = ProgressiveSearchEngine(
            sources = listOf(fastImdb, midCinemeta, stalledEngine, failingEngine),
            perSourceTimeoutMs = 200L,
            hardCeilingMs = 500L,
        )

        val emissions = engine.searchProgressively(
            rawQuery = "Matrix",
            category = SearchCategory.MOVIES,
        ).toList()

        assertTrue("Expected progressive emissions before slower engine finishes", emissions.size >= 2)
        // First emission should arrive immediately with the fast IMDb item
        assertEquals(1, emissions.first().size)
        assertEquals("tt0133093", emissions.first().first().exactId)

        // Final emission should deduplicate tt0133093 and enrich it with poster/rating while excluding stalledEngine
        val finalBatch = emissions.last()
        assertEquals(2, finalBatch.size)
        val matrix = finalBatch.first { it.exactId == "tt0133093" }
        assertEquals("https://images.example.com/matrix.jpg", matrix.posterUrl)
        assertEquals(8.7, matrix.rating ?: 0.0, 0.001)
        assertTrue(finalBatch.none { it.exactId == "tt9999999" })
    }

    @Test
    fun progressiveSearch_deduplicatesByNormalizedTitleAndYearAcrossEngines() = runBlocking {
        val engineA = ProgressiveSearchSource("engine_a") { _, _ ->
            listOf(
                MediaItem(
                    exactId = "101",
                    source = MediaSource.TVMAZE_TV,
                    title = "Breaking Bad!",
                    year = "2008",
                ),
            )
        }
        val engineB = ProgressiveSearchSource("engine_b") { _, _ ->
            delay(20L)
            listOf(
                MediaItem(
                    exactId = "tt0903747",
                    source = MediaSource.CINEMETA_SERIES,
                    title = "Breaking Bad",
                    year = "2008",
                    posterUrl = "https://images.example.com/bb.jpg",
                    rating = 9.5,
                ),
            )
        }

        val engine = ProgressiveSearchEngine(
            sources = listOf(engineA, engineB),
            perSourceTimeoutMs = 500L,
            hardCeilingMs = 1_000L,
        )

        val finalBatch = engine.searchProgressively("Breaking Bad", SearchCategory.TV).toList().last()
        assertEquals(1, finalBatch.size)
        assertEquals("tt0903747", finalBatch.first().exactId)
        assertEquals(9.5, finalBatch.first().rating ?: 0.0, 0.001)
    }

    // --- 2. Archive.org Quality & Anti-Clip Firewall ---

    @Test
    fun archiveFirewall_queryExcludesBorrowOnlyAndClipSubjects() {
        val query = ArchiveApi.buildCleanMovieSearchQuery("night of the living dead")
        assertTrue(query.contains("NOT collection:(inlibrary OR printdisabled)"))
        assertTrue(query.contains("NOT subject:(gameplay OR gaming OR walkthrough OR amv OR review OR reaction)"))
        assertTrue(query.contains("night of the living dead"))
    }

    @Test
    fun archiveFirewall_blocksInlibraryPrintdisabledAndGameplayMetadata() {
        assertTrue(
            PlaybackResolver.isBlockedArchiveMetadata(
                collections = listOf("feature_films", "inlibrary"),
                subjects = emptyList(),
                title = "Some Film",
            ),
        )
        assertTrue(
            PlaybackResolver.isBlockedArchiveMetadata(
                collections = listOf("printdisabled"),
                subjects = emptyList(),
                title = "Book Scan",
            ),
        )
        assertTrue(
            PlaybackResolver.isBlockedArchiveMetadata(
                collections = listOf("opensource_movies"),
                subjects = listOf("Gaming", "Walkthrough"),
                title = "Boss Fight Part 1",
            ),
        )
        assertTrue(
            PlaybackResolver.isBlockedArchiveMetadata(
                collections = listOf("opensource_movies"),
                subjects = emptyList(),
                title = "Anime AMV Reaction",
            ),
        )
        assertFalse(
            PlaybackResolver.isBlockedArchiveMetadata(
                collections = listOf("feature_films", "classic_cinema"),
                subjects = listOf("horror", "public domain"),
                title = "Night of the Living Dead (1968)",
            ),
        )
    }

    @Test
    fun archiveFirewall_ranksOriginalMasterFirstAndBans512kbAndOgv() {
        val files = listOf(
            ArchiveFileDto(name = "movie_512kb.mp4", source = "derivative", size = "900000000"),
            ArchiveFileDto(name = "movie.ogv", source = "original", size = "999999999"),
            ArchiveFileDto(name = "movie_derivative_big.mp4", source = "derivative", size = "1500000000"),
            ArchiveFileDto(name = "movie_original_sd.mp4", source = "original", size = "600000000"),
            ArchiveFileDto(name = "movie_original_hd.mp4", source = "original", size = "2200000000"),
        )

        val ranked = PlaybackResolver.rankArchiveVideoFiles(files)

        assertTrue(ranked.none { it.name.orEmpty().endsWith("_512kb.mp4") })
        assertTrue(ranked.none { it.name.orEmpty().endsWith(".ogv") })
        assertEquals(3, ranked.size)
        // Strict source == "original" first, sorted by descending byte size
        assertEquals("movie_original_hd.mp4", ranked[0].name)
        assertEquals("movie_original_sd.mp4", ranked[1].name)
        assertEquals("movie_derivative_big.mp4", ranked[2].name)
    }

    // --- 3. YouTube Error 153 Embed HTML & Native vs Embed Routing ---

    @Test
    fun playbackMediaRouter_routesDirectStreamsToExoPlayerAndHtmlToWebView() {
        assertEquals(PlaybackMediaRoute.EXO_PLAYER, PlaybackMediaRouter.route("https://cdn.example.com/movie.m3u8"))
        assertEquals(PlaybackMediaRoute.EXO_PLAYER, PlaybackMediaRouter.route("https://cdn.example.com/manifest.mpd"))
        assertEquals(PlaybackMediaRoute.EXO_PLAYER, PlaybackMediaRouter.route("https://cdn.example.com/video.mp4?token=1"))
        assertEquals(PlaybackMediaRoute.EXO_PLAYER, PlaybackMediaRouter.route("https://cdn.example.com/release.mkv"))
        assertEquals(
            PlaybackMediaRoute.EXO_PLAYER,
            PlaybackMediaRouter.route("https://cdn.example.com/stream/123", mimeType = "application/x-mpegurl"),
        )

        assertEquals(
            PlaybackMediaRoute.EMBED_WEBVIEW,
            PlaybackMediaRouter.route("https://www.youtube.com/embed/dQw4w9WgXcQ"),
        )
        assertEquals(
            PlaybackMediaRoute.EMBED_WEBVIEW,
            PlaybackMediaRouter.route("https://player.example.com/embed/movie.html", mimeType = "text/html"),
        )
    }

    @Test
    fun youtubeError153EmbedHtml_includesAppOriginAndStrictOriginReferrerPolicy() {
        val baseUrl = PlaybackMediaRouter.embedOriginBaseUrl()
        assertEquals("https://${BuildConfig.APPLICATION_ID}", baseUrl)

        val html = PlaybackMediaRouter.buildYoutubeEmbedHtml("dQw4w9WgXcQ")
        assertNotNull(html)
        assertTrue(html!!.contains("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ"))
        assertTrue(html.contains("""referrerpolicy="strict-origin-when-cross-origin""""))
        assertTrue(html.contains("""name="referrer" content="strict-origin-when-cross-origin""""))

        assertNull(PlaybackMediaRouter.buildYoutubeEmbedHtml("invalid<script>"))
        assertNull(PlaybackMediaRouter.buildGenericEmbedHtml("javascript:alert(1)"))
    }

    // --- 4. SafeFallbackDns (DoH -> Dns.SYSTEM) ---

    @Test
    fun safeFallbackDns_usesPrimaryWhenHealthy_andFallsBackImmediatelyOnErrors() {
        val dohAddr = listOf(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)))
        val sysAddr = listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)))
        fun fakeDns(block: (String) -> List<InetAddress>): Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = block(hostname)
        }

        val healthyDns = SafeFallbackDns(
            primaryDns = fakeDns { dohAddr },
            fallbackDns = fakeDns { sysAddr },
        )
        assertEquals(dohAddr, healthyDns.lookup("example.com"))

        val ioFailDns = SafeFallbackDns(
            primaryDns = fakeDns { throw IOException("DoH TLS timeout") },
            fallbackDns = fakeDns { sysAddr },
        )
        assertEquals(sysAddr, ioFailDns.lookup("example.com"))

        val unknownHostDns = SafeFallbackDns(
            primaryDns = fakeDns { throw UnknownHostException("NXDOMAIN from DoH") },
            fallbackDns = fakeDns { sysAddr },
        )
        assertEquals(sysAddr, unknownHostDns.lookup("example.com"))

        val emptyDohDns = SafeFallbackDns(
            primaryDns = fakeDns { emptyList() },
            fallbackDns = fakeDns { sysAddr },
        )
        assertEquals(sysAddr, emptyDohDns.lookup("example.com"))
    }

    // --- 5. Pre-seeded Stremio Addons, PeerTube Blocking, AniSkip/IntroDB, DeepMetadata & Codec Coordinator ---

    @Test
    fun defaultStremioAddons_blockPenguAndNoTorrent2_andBlockPeerTubeHosts() {
        val urls = RemoteProviderConfigRepository.DEFAULT_STREMIO_ADDON_ENDPOINTS.map { it.baseUrl }
        assertFalse(urls.any { it.contains("pengu.uk", ignoreCase = true) })
        assertFalse(urls.any { it.contains("notorrent2.workers.dev", ignoreCase = true) })
        assertTrue(com.example.data.remote.provider.StreamContentFilter.isBlockedAddonHost("https://pengu.uk/manifest.json"))
        assertTrue(com.example.data.remote.provider.StreamContentFilter.isBlockedAddonHost("https://addon.notorrent2.workers.dev/manifest.json"))

        assertTrue(StremioAddonProvider.isPeerTubeHost("https://peertube.tv/videos/watch/123"))
        assertTrue(StremioAddonProvider.isPeerTubeHost("https://tilvids.com/w/abc"))
        assertFalse(StremioAddonProvider.isPeerTubeHost("https://cdn.example.com/stream.m3u8"))
    }

    @Test
    fun skipSegmentsRepository_parsesAniSkipAndIntroDbPayloads() {
        val repo = SkipSegmentsRepository(OkHttpClient(), moshi)

        val aniSkipJson = """
            {
              "found": true,
              "results": [
                {
                  "skipType": "op",
                  "interval": { "startTime": 85.0, "endTime": 175.0 }
                },
                {
                  "skipType": "ed",
                  "interval": { "startTime": 1320.5, "endTime": 1410.0 }
                }
              ]
            }
        """.trimIndent()
        val aniSegments = repo.parseAniSkipJson(aniSkipJson)
        assertEquals(2, aniSegments.size)
        assertEquals(SkipSegmentType.INTRO, aniSegments[0].type)
        assertEquals(85_000L, aniSegments[0].startMs)
        assertEquals(175_000L, aniSegments[0].endMs)
        assertEquals(SkipSegmentType.OUTRO, aniSegments[1].type)

        val introDbJson = """
            {
              "intro": { "start_sec": 30.0, "end_sec": 90.0 },
              "recap": { "start_sec": 0.0, "end_sec": 25.0 }
            }
        """.trimIndent()
        val introSegments = repo.parseIntroDbJson(introDbJson)
        assertEquals(2, introSegments.size)
        assertEquals(SkipSegmentType.RECAP, introSegments[0].type)
        assertEquals(SkipSegmentType.INTRO, introSegments[1].type)
        assertEquals(30_000L, introSegments[1].startMs)
        assertEquals(90_000L, introSegments[1].endMs)
    }

    @Test
    fun deepMetadataHydrator_parsesImdbGraphQlEpisodesAndAnimeThemes() {
        val hydrator = DeepMetadataHydrator(OkHttpClient(), moshi)

        val imdbJson = """
            {
              "data": {
                "title": {
                  "episodes": {
                    "episodes": {
                      "edges": [
                        {
                          "node": {
                            "id": "tt0959621",
                            "titleText": { "text": "Pilot" },
                            "series": { "episodeNumber": { "seasonNumber": 1, "episodeNumber": 1 } },
                            "plot": { "plotText": { "plainText": "A chemistry teacher gets a diagnosis." } },
                            "primaryImage": { "url": "https://m.media-amazon.com/pilot.jpg" },
                            "ratingsSummary": { "aggregateRating": 9.1 }
                          }
                        },
                        {
                          "node": {
                            "id": "tt1054724",
                            "titleText": { "text": "Seven Thirty-Seven" },
                            "series": { "episodeNumber": { "seasonNumber": 2, "episodeNumber": 1 } }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val hydrated = hydrator.parseImdbGraphQlResponse(imdbJson)
        assertNotNull(hydrated)
        assertEquals("imdb_graphql", hydrated!!.source)
        assertEquals(2, hydrated.seasons.size)
        assertEquals("Pilot", hydrated.episodesBySeason[1]?.first()?.title)
        assertEquals("Seven Thirty-Seven", hydrated.episodesBySeason[2]?.first()?.title)

        val themesJson = """
            {
              "anime": [
                {
                  "animethemes": [
                    {
                      "type": "OP",
                      "slug": "OP1",
                      "song": { "title": "Guren no Yumiya" },
                      "animethemeentries": [
                        {
                          "videos": [
                            { "link": "https://v.animethemes.moe/ShingekiNoKyojin-OP1.webm" }
                          ]
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val themes = hydrator.parseAnimeThemesResponse(themesJson)
        assertEquals(1, themes.size)
        assertEquals("OP1", themes.first().slug)
        assertEquals("Guren no Yumiya", themes.first().songTitle)
    }

    @Test
    fun codecCoordinator_enforcesPrioritySoftwarePreviewCodecsAndLoadControlBudgets() {
        // Priority order: MAIN_PLAYER > SHORTS_OR_LIVE_TV > INLINE_PREVIEW
        assertTrue(CodecSessionPriority.MAIN_PLAYER.rank > CodecSessionPriority.SHORTS_OR_LIVE_TV.rank)
        assertTrue(CodecSessionPriority.SHORTS_OR_LIVE_TV.rank > CodecSessionPriority.INLINE_PREVIEW.rank)
        assertEquals(160L, OmniCodecResourceCoordinator.TEARDOWN_HANDOFF_MS)

        // Software-first preview codec recognition
        assertTrue(OmniCodecResourceCoordinator.isSoftwareCodecName("c2.android.avc.decoder"))
        assertTrue(OmniCodecResourceCoordinator.isSoftwareCodecName("OMX.google.h264.decoder"))
        assertFalse(OmniCodecResourceCoordinator.isSoftwareCodecName("c2.qti.avc.decoder"))

        // Network-aware LoadControl memory caps
        val preview = resolveOmniLoadControlSpec(OmniPlaybackLoadProfile.PREVIEW, isMeteredNetwork = false)
        assertEquals(6 * 1024 * 1024, preview.targetBufferBytes)

        val liveTv = resolveOmniLoadControlSpec(OmniPlaybackLoadProfile.LIVE_TV, isMeteredNetwork = false)
        assertEquals(12 * 1024 * 1024, liveTv.targetBufferBytes)

        val vodCellular = resolveOmniLoadControlSpec(OmniPlaybackLoadProfile.VOD, isMeteredNetwork = true)
        assertEquals(24 * 1024 * 1024, vodCellular.targetBufferBytes)

        val vodWifi = resolveOmniLoadControlSpec(OmniPlaybackLoadProfile.VOD, isMeteredNetwork = false)
        assertEquals(64 * 1024 * 1024, vodWifi.targetBufferBytes)
    }
}
