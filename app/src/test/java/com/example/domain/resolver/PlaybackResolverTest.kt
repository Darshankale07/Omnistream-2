package com.example.domain.resolver

import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.dto.ArchiveFileDto
import com.example.data.remote.dto.ArchiveItemMetadataDto
import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackResolutionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResolverTest {

    private class FakeArchiveApi(
        private val metadataById: Map<String, ArchiveMetadataResponseDto> = emptyMap(),
    ) : ArchiveApi {
        var searchCalled = false
            private set

        override suspend fun searchMovies(
            query: String,
            fields: List<String>,
            sort: String,
            rows: Int,
            page: Int,
            output: String,
        ): ArchiveSearchResponseDto {
            searchCalled = true
            return ArchiveSearchResponseDto()
        }

        override suspend fun getMetadata(identifier: String): ArchiveMetadataResponseDto {
            return metadataById[identifier] ?: ArchiveMetadataResponseDto()
        }
    }

    private class FakeIptvApi(
        private val channels: List<IptvChannelDto> = emptyList(),
        private val streams: List<IptvStreamDto> = emptyList(),
    ) : IptvApi {
        override suspend fun getChannels(): List<IptvChannelDto> = channels
        override suspend fun getStreams(): List<IptvStreamDto> = streams
    }

    @Test
    fun `archive exact ID resolves valid movie with mp4 and subtitles over HTTPS`() = runTest {
        val archiveApi = FakeArchiveApi(
            metadataById = mapOf(
                "night_of_the_living_dead" to ArchiveMetadataResponseDto(
                    server = "ia800100.us.archive.org",
                    dir = "/10/items/night_of_the_living_dead",
                    metadata = ArchiveItemMetadataDto(
                        identifier = "night_of_the_living_dead",
                        title = "Night of the Living Dead",
                        mediatype = "movies",
                        runtime = "96 min",
                    ),
                    files = listOf(
                        ArchiveFileDto(name = "poster.jpg", format = "JPEG"),
                        ArchiveFileDto(
                            name = "night_of_the_living_dead.mp4",
                            format = "MPEG4",
                            length = "5760.0",
                            size = "700000000",
                        ),
                        ArchiveFileDto(name = "english.vtt", format = "WebVTT"),
                    ),
                ),
            ),
        )
        val resolver = PlaybackResolver(archiveApi, FakeIptvApi())

        val result = resolver.resolve(
            source = MediaSource.ARCHIVE_MOVIE,
            exactId = "night_of_the_living_dead",
            expectedDurationSeconds = 5700L,
        )

        assertTrue(result is PlaybackResolutionResult.Success)
        val playback = (result as PlaybackResolutionResult.Success).playback
        assertEquals("night_of_the_living_dead", playback.exactId)
        assertEquals(
            "https://ia800100.us.archive.org/10/items/night_of_the_living_dead/night_of_the_living_dead.mp4",
            playback.streamUrl,
        )
        assertEquals("video/mp4", playback.mimeType)
        assertEquals(1, playback.externalSubtitles.size)
        assertTrue(playback.externalSubtitles.first().url.startsWith("https://"))
        assertFalse("Resolver must never search by title/keyword", archiveApi.searchCalled)
    }

    @Test
    fun `archive rejects wrong mediatype and never searches for fallback`() = runTest {
        val archiveApi = FakeArchiveApi(
            metadataById = mapOf(
                "audio_book_123" to ArchiveMetadataResponseDto(
                    server = "ia800100.us.archive.org",
                    dir = "/1/items/audio_book_123",
                    metadata = ArchiveItemMetadataDto(
                        identifier = "audio_book_123",
                        title = "Audio Item",
                        mediatype = "audio",
                    ),
                    files = listOf(ArchiveFileDto(name = "track.mp4", length = "3600")),
                ),
            ),
        )
        val resolver = PlaybackResolver(archiveApi, FakeIptvApi())

        val result = resolver.resolve(MediaSource.ARCHIVE_MOVIE, "audio_book_123")

        assertEquals(
            PlaybackResolutionResult.Failure(PlaybackErrorReason.WRONG_MEDIATYPE),
            result,
        )
        assertFalse(archiveApi.searchCalled)
    }

    @Test
    fun `archive rejects identifier mismatch`() = runTest {
        val archiveApi = FakeArchiveApi(
            metadataById = mapOf(
                "requested_id" to ArchiveMetadataResponseDto(
                    metadata = ArchiveItemMetadataDto(
                        identifier = "different_id",
                        mediatype = "movies",
                    ),
                    files = listOf(ArchiveFileDto(name = "film.mp4", length = "5000")),
                ),
            ),
        )
        val resolver = PlaybackResolver(archiveApi, FakeIptvApi())

        val result = resolver.resolve(MediaSource.ARCHIVE_MOVIE, "requested_id")

        assertEquals(
            PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH),
            result,
        )
    }

    @Test
    fun `archive rejects when no playable mp4 or m3u8 exists`() = runTest {
        val archiveApi = FakeArchiveApi(
            metadataById = mapOf(
                "ogv_only_film" to ArchiveMetadataResponseDto(
                    metadata = ArchiveItemMetadataDto(
                        identifier = "ogv_only_film",
                        mediatype = "movies",
                    ),
                    files = listOf(
                        ArchiveFileDto(name = "film.ogv", format = "Ogg Video", length = "4200"),
                        ArchiveFileDto(name = "thumb.jpg", format = "JPEG"),
                    ),
                ),
            ),
        )
        val resolver = PlaybackResolver(archiveApi, FakeIptvApi())

        val result = resolver.resolve(MediaSource.ARCHIVE_MOVIE, "ogv_only_film")

        assertEquals(
            PlaybackResolutionResult.Failure(PlaybackErrorReason.NO_PLAYABLE_STREAM),
            result,
        )
    }

    @Test
    fun `archive rejects when file duration does not roughly match expected duration`() = runTest {
        val archiveApi = FakeArchiveApi(
            metadataById = mapOf(
                "trailer_only" to ArchiveMetadataResponseDto(
                    metadata = ArchiveItemMetadataDto(
                        identifier = "trailer_only",
                        mediatype = "movies",
                        runtime = "95 min",
                    ),
                    files = listOf(
                        ArchiveFileDto(name = "preview_clip.mp4", format = "MPEG4", length = "30.0"),
                    ),
                ),
            ),
        )
        val resolver = PlaybackResolver(archiveApi, FakeIptvApi())

        val result = resolver.resolve(
            source = MediaSource.ARCHIVE_MOVIE,
            exactId = "trailer_only",
            expectedDurationSeconds = 5700L,
        )

        assertEquals(
            PlaybackResolutionResult.Failure(PlaybackErrorReason.DURATION_MISMATCH),
            result,
        )
    }

    @Test
    fun `tmdb sources are never resolved for in-app playback`() = runTest {
        val resolver = PlaybackResolver(FakeArchiveApi(), FakeIptvApi())

        val movieResult = resolver.resolve(MediaSource.TMDB_MOVIE, "550")
        val tvResult = resolver.resolve(MediaSource.TMDB_TV, "1396")

        assertEquals(PlaybackResolutionResult.Failure(PlaybackErrorReason.INVALID_SOURCE), movieResult)
        assertEquals(PlaybackResolutionResult.Failure(PlaybackErrorReason.INVALID_SOURCE), tvResult)
    }

    @Test
    fun `iptv resolves strictly by exact channel ID over HTTPS`() = runTest {
        val iptvApi = FakeIptvApi(
            channels = listOf(
                IptvChannelDto(id = "NewsNet.us", name = "News Net", isNsfw = false),
                IptvChannelDto(id = "Cleartext.us", name = "Cleartext Channel", isNsfw = false),
                IptvChannelDto(id = "Blocked.xx", name = "Adult Channel", isNsfw = true),
            ),
            streams = listOf(
                IptvStreamDto(channel = "NewsNet.us", url = "http://insecure.example/live.m3u8"),
                IptvStreamDto(channel = "NewsNet.us", url = "https://secure.example/live.m3u8"),
                IptvStreamDto(channel = "Cleartext.us", url = "http://only-http.example/stream.m3u8"),
                IptvStreamDto(channel = "Blocked.xx", url = "https://adult.example/stream.m3u8"),
            ),
        )
        val resolver = PlaybackResolver(FakeArchiveApi(), iptvApi)

        val ok = resolver.resolve(MediaSource.IPTV_CHANNEL, "NewsNet.us")
        assertTrue(ok is PlaybackResolutionResult.Success)
        val playback = (ok as PlaybackResolutionResult.Success).playback
        assertEquals("https://secure.example/live.m3u8", playback.streamUrl)
        assertTrue(playback.isLive)

        // Unknown channel ID must NOT match by name ("News Net") or fallback
        val unknown = resolver.resolve(MediaSource.IPTV_CHANNEL, "News Net")
        assertEquals(PlaybackResolutionResult.Failure(PlaybackErrorReason.ID_MISMATCH), unknown)

        // Cleartext-only channel must be blocked
        val httpOnly = resolver.resolve(MediaSource.IPTV_CHANNEL, "Cleartext.us")
        assertEquals(PlaybackResolutionResult.Failure(PlaybackErrorReason.NON_HTTPS_STREAM), httpOnly)

        // NSFW channel must be blocked
        val nsfw = resolver.resolve(MediaSource.IPTV_CHANNEL, "Blocked.xx")
        assertEquals(PlaybackResolutionResult.Failure(PlaybackErrorReason.NSFW_BLOCKED), nsfw)
    }
}
