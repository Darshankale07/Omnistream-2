package com.example.ui.player

import android.content.Intent
import android.net.Uri
import com.example.data.remote.subtitles.OnlineSubtitleSearchRepository
import com.example.data.remote.subtitles.OpenSubtitlesV3Client
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WatchScreenAndProToolsTest {

    @Test
    fun watchPartyDeepLinkParser_enforcesStrictAllowList() {
        assertEquals("AB12CD", WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://party/AB12CD"))
        assertEquals("XY98ZW", WatchPartyDeepLinkParser.parseRoomCode(Uri.parse("omnistream://party/XY98ZW")))
        assertEquals("omnistream://party/AB12CD", WatchPartyDeepLinkParser.buildDeepLink("ab12cd"))

        // Reject invalid schemes, hosts, traversal, extra segments, and bad codes
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("https://party/AB12CD"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://other/AB12CD"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://party/../AB12CD"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://party/AB12CD/extra"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://party/abc123"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://party/AB12"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://party/AB12CD99"))
        assertNull(WatchPartyDeepLinkParser.parseRoomCodeString("omnistream://user@party/AB12CD"))
    }

    @Test
    fun watchPartyEngine_hostsSyncsChatEmojiAndDrift() = runTest {
        val client = OkHttpClient()
        val host = WatchPartyEngine(httpClient = client)
        val guest = WatchPartyEngine(httpClient = client)

        try {
            val hostState = host.hostRoom(
                initialPositionMs = 42_000L,
                isPlaying = true,
                playbackSpeed = 1.0f,
                bindHost = "127.0.0.1",
            )
            assertTrue(hostState.isActive)
            assertTrue(hostState.isHost)
            assertTrue(WatchPartyDeepLinkParser.ROOM_CODE_REGEX.matches(hostState.roomCode))
            assertEquals("omnistream://party/${hostState.roomCode}", hostState.shareLink)
            assertTrue(host.boundPort > 0)

            val guestState = guest.joinRoom(hostState.roomCode, hostState.hostLanEndpoint)
            assertNotNull(guestState)
            assertFalse(guestState!!.isHost)

            // Guest sends chat & emoji to host over LAN HTTP
            guest.sendChatMessage("Alex", "Hello\u0000Watch Party!")
            guest.sendEmojiBurst("Alex", "🔥")

            val (syncedState, adjustment) = guest.pollGuestSync(
                localPositionMs = 40_000L,
                localIsPlaying = false,
            )
            assertNotNull(adjustment)
            assertTrue(adjustment!!.shouldPlay)
            assertNotNull(adjustment.targetPositionMs)
            assertTrue(adjustment.targetPositionMs!! >= 42_000L)
            assertTrue(syncedState.messages.any { it.text == "Hello Watch Party!" })
            assertTrue(syncedState.emojiBursts.any { it.emoji == "🔥" })
        } finally {
            guest.leaveRoom()
            host.leaveRoom()
        }
    }

    @Test
    fun lanCastHttpBridge_servesTokenizedPlaylistAndRejectsUnauthorizedPaths() {
        val bridge = LanCastHttpBridge()
        val client = OkHttpClient()

        try {
            // Reject insecure http:// upstream URLs
            assertNull(bridge.start("http://insecure.example.com/movie.m3u8", "Bad"))

            val bridgeUrl = bridge.start(
                streamUrl = "https://cdn.example.com/live/master.m3u8",
                title = "Demo Movie",
                bindHost = "127.0.0.1",
            )
            assertNotNull(bridgeUrl)
            assertTrue(bridge.isRunning)
            assertTrue(bridge.boundPort > 0)

            // Valid tokenized path returns 200 OK with HLS playlist
            client.newCall(Request.Builder().url(bridgeUrl!!).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                val body = resp.body?.string().orEmpty()
                assertTrue(body.contains("#EXTM3U"))
                assertTrue(body.contains("https://cdn.example.com/live/master.m3u8"))
            }

            // Wrong token path returns 404 Not Found
            val badUrl = "http://127.0.0.1:${bridge.boundPort}/wrongtoken/stream.m3u8"
            client.newCall(Request.Builder().url(badUrl).get().build()).execute().use { resp ->
                assertEquals(404, resp.code)
            }
        } finally {
            bridge.stop()
            assertFalse(bridge.isRunning)
        }
    }

    @Test
    fun externalPlayerIntent_includesVideoMimeTitleExactPositionAndRejectsUnsafeSchemes() {
        val intent = CastAndExternalPlayerBridge.buildExternalPlayerIntent(
            streamUrl = "https://cdn.example.com/film/stream.m3u8",
            title = "Interstellar",
            positionMs = 123_456L,
        )
        assertNotNull(intent)
        assertEquals(Intent.ACTION_VIEW, intent!!.action)
        assertEquals("video/*", intent.type)
        assertEquals("https://cdn.example.com/film/stream.m3u8", intent.data.toString())
        assertEquals("Interstellar", intent.getStringExtra("title"))
        assertEquals(123_456, intent.getIntExtra("position", -1))
        assertEquals(123_456L, intent.getLongExtra("position_ms", -1L))

        assertNull(CastAndExternalPlayerBridge.buildExternalPlayerIntent("javascript:alert(1)", "X", 0L))
        assertNull(CastAndExternalPlayerBridge.buildExternalPlayerIntent("file:///etc/passwd", "X", 0L))
        assertNull(CastAndExternalPlayerBridge.buildExternalPlayerIntent("data:text/html,hi", "X", 0L))
    }

    @Test
    fun audioDspController_loudnessBoostAnd5BandPresetsAreAccurate() {
        assertEquals(0, AudioDspController.computeLoudnessGainMb(90))
        assertEquals(0, AudioDspController.computeLoudnessGainMb(100))
        assertEquals(750, AudioDspController.computeLoudnessGainMb(150))
        assertEquals(1500, AudioDspController.computeLoudnessGainMb(200))
        assertEquals(1500, AudioDspController.computeLoudnessGainMb(260))

        AudioDspPreset.entries.forEach { preset ->
            assertEquals(5, preset.bandLevelsMb.size)
        }
        assertEquals(0, AudioDspController.nearestCanonicalBandIndex(60))
        assertEquals(2, AudioDspController.nearestCanonicalBandIndex(900))
        assertEquals(4, AudioDspController.nearestCanonicalBandIndex(14000))
    }

    @Test
    fun srtVttCueParser_parsesBothFormatsAndApplies100msSyncOffset() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,000
            <i>Hello</i> world!

            2
            00:00:04,500 --> 00:00:06,000
            {\an8}Second line
        """.trimIndent()

        val vtt = """
            WEBVTT

            00:01.000 --> 00:03.000
            Bonjour le monde!
        """.trimIndent()

        val primaryCues = SrtVttCueParser.parse(srt)
        val secondaryCues = SrtVttCueParser.parse(vtt)
        assertEquals(2, primaryCues.size)
        assertEquals(1, secondaryCues.size)

        // Exact cue match
        assertEquals("Hello world!", SrtVttCueParser.activeCueTextAt(primaryCues, 1_500L, offsetMs = 0L))
        assertEquals("Bonjour le monde!", SrtVttCueParser.activeCueTextAt(secondaryCues, 1_500L, offsetMs = 0L))
        assertEquals("Second line", SrtVttCueParser.activeCueTextAt(primaryCues, 5_000L, offsetMs = 0L))

        // +200ms offset delays cue start from 1000ms -> 1200ms
        assertNull(SrtVttCueParser.activeCueTextAt(primaryCues, 1_100L, offsetMs = 200L))
        assertEquals("Hello world!", SrtVttCueParser.activeCueTextAt(primaryCues, 1_250L, offsetMs = 200L))
    }

    @Test
    fun abRepeatAspectRatioAndOnlineSubtitleV1ParsingWork() {
        // A-B Repeat loop state machine
        var ab = AbRepeatLoopState()
        ab = ab.toggleStep(10_000L)
        assertEquals(10_000L, ab.pointAMs)
        assertNull(ab.pointBMs)
        ab = ab.toggleStep(25_000L)
        assertTrue(ab.isActive)
        assertFalse(ab.shouldLoopBackToA(24_000L))
        assertTrue(ab.shouldLoopBackToA(25_100L))
        ab = ab.toggleStep(26_000L)
        assertFalse(ab.isActive)

        // All 5 aspect ratio modes cycle cleanly
        assertEquals(5, OttAspectRatioMode.entries.size)
        assertEquals(OttAspectRatioMode.FILL, OttAspectRatioMode.FIT.next())
        assertEquals(OttAspectRatioMode.RATIO_16_9, OttAspectRatioMode.FILL.next())
        assertEquals(OttAspectRatioMode.RATIO_21_9, OttAspectRatioMode.RATIO_16_9.next())
        assertEquals(OttAspectRatioMode.STRETCH, OttAspectRatioMode.RATIO_21_9.next())
        assertEquals(OttAspectRatioMode.FIT, OttAspectRatioMode.STRETCH.next())

        // Video calibration matrix & filename slug sanitization
        val cal = VideoCalibrationState(contrast = 1.2f, saturation = 1.3f, nightWarmth = 0.5f)
        assertTrue(cal.isModified)
        assertEquals(20, cal.toAndroidColorMatrix().array.size)
        assertEquals("Dune_Part_Two_4K", FrameScreenshotCapturer.sanitizeFileSlug("Dune: Part Two / 4K!"))

        // OpenSubtitles REST v1 JSON parsing
        val client = OkHttpClient()
        val moshi = com.squareup.moshi.Moshi.Builder()
            .addLast(com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory())
            .build()
        val repo = OnlineSubtitleSearchRepository(
            httpClient = client,
            openSubtitlesV3Client = OpenSubtitlesV3Client(client, moshi),
            moshi = moshi,
        )
        val v1Json = """
            {
              "data": [
                {
                  "id": "101",
                  "attributes": {
                    "language": "en",
                    "release": "Dune.2024.WEB-DL",
                    "download_count": 9000,
                    "files": [{ "file_id": 777123, "file_name": "dune.en.srt" }]
                  }
                }
              ]
            }
        """.trimIndent()
        val tracks = repo.parseOpenSubtitlesV1Response(v1Json)
        assertEquals(1, tracks.size)
        assertEquals("osv1://file/777123", tracks.first().url)
        assertTrue(tracks.first().label.contains("English"))
    }
}
