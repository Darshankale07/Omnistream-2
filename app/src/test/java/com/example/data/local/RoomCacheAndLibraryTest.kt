package com.example.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.entity.CachedCatalogEntity
import com.example.data.repository.LibraryRepository
import com.example.domain.model.HomeSection
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomCacheAndLibraryTest {

    private lateinit var db: OmniDatabase
    private lateinit var libraryRepository: LibraryRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, OmniDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        libraryRepository = LibraryRepository(
            watchlistDao = db.watchlistDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `room catalog cache persists sections in sort order and supports isolated section refresh`() = runTest {
        val dao = db.catalogCacheDao()
        val now = System.currentTimeMillis()

        val freeItems = listOf(
            CachedCatalogEntity(
                section = HomeSection.FREE_TO_WATCH.name,
                mediaKey = "ARCHIVE_MOVIE:film_a",
                exactId = "film_a",
                source = MediaSource.ARCHIVE_MOVIE.name,
                title = "Film A",
                subtitle = "1968 • Free",
                overview = "Classic",
                posterUrl = "https://archive.org/services/img/film_a",
                backdropUrl = null,
                year = "1968",
                rating = null,
                durationSeconds = 5400L,
                sortOrder = 0,
                cachedAt = now,
            ),
            CachedCatalogEntity(
                section = HomeSection.FREE_TO_WATCH.name,
                mediaKey = "ARCHIVE_MOVIE:film_b",
                exactId = "film_b",
                source = MediaSource.ARCHIVE_MOVIE.name,
                title = "Film B",
                subtitle = "1959 • Free",
                overview = "Sci-Fi",
                posterUrl = "https://archive.org/services/img/film_b",
                backdropUrl = null,
                year = "1959",
                rating = null,
                durationSeconds = 4800L,
                sortOrder = 1,
                cachedAt = now,
            ),
        )
        val liveItems = listOf(
            CachedCatalogEntity(
                section = HomeSection.LIVE_TV.name,
                mediaKey = "IPTV_CHANNEL:PublicNews.us",
                exactId = "PublicNews.us",
                source = MediaSource.IPTV_CHANNEL.name,
                title = "Public News",
                subtitle = "US • News",
                overview = "Live",
                posterUrl = null,
                backdropUrl = null,
                year = null,
                rating = null,
                durationSeconds = null,
                sortOrder = 0,
                cachedAt = now,
            ),
        )

        dao.replaceSection(HomeSection.FREE_TO_WATCH.name, freeItems)
        dao.replaceSection(HomeSection.LIVE_TV.name, liveItems)

        val readFree = dao.observeSection(HomeSection.FREE_TO_WATCH.name).first()
        assertEquals(listOf("film_a", "film_b"), readFree.map { it.exactId })

        // Replacing FREE_TO_WATCH updates its rows without touching LIVE_TV
        dao.replaceSection(HomeSection.FREE_TO_WATCH.name, listOf(freeItems[1].copy(sortOrder = 0)))
        val updatedFree = dao.observeSection(HomeSection.FREE_TO_WATCH.name).first()
        val unchangedLive = dao.observeSection(HomeSection.LIVE_TV.name).first()
        assertEquals(listOf("film_b"), updatedFree.map { it.exactId })
        assertEquals(listOf("PublicNews.us"), unchangedLive.map { it.exactId })

        // Clearing cache removes all catalog cache rows
        dao.clearAll()
        assertEquals(0, dao.observeCount().first())
    }

    @Test
    fun `watchlist and exact resume continue watching persist and clear independently`() = runTest {
        val archiveMovie = MediaItem(
            exactId = "charade_1963",
            source = MediaSource.ARCHIVE_MOVIE,
            title = "Charade",
            subtitle = "1963 • Free",
            durationSeconds = 6780L,
        )

        // Toggle watchlist on and verify
        val added = libraryRepository.toggleWatchlist(archiveMovie)
        assertTrue(added)
        assertTrue(libraryRepository.observeIsInWatchlist(MediaSource.ARCHIVE_MOVIE, "charade_1963").first())
        assertEquals(1, libraryRepository.watchlist.first().size)

        // Save resume position at 12m 35s (755,000 ms)
        libraryRepository.savePlaybackProgress(
            item = archiveMovie,
            positionMs = 755_000L,
            durationMs = 6_780_000L,
        )

        assertEquals(
            755_000L,
            libraryRepository.getSavedPositionMs(MediaSource.ARCHIVE_MOVIE, "charade_1963"),
        )
        val continueList = libraryRepository.continueWatching.first()
        assertEquals(1, continueList.size)
        assertEquals(755_000L, continueList.first().positionMs)

        // Clearing catalog cache does NOT erase watchlist or continue watching
        db.catalogCacheDao().clearAll()
        assertEquals(1, libraryRepository.watchlist.first().size)
        assertEquals(1, libraryRepository.continueWatching.first().size)

        // Reaching >= 95% marks item completed and removes it from Continue Watching (stays in History)
        libraryRepository.savePlaybackProgress(
            item = archiveMovie,
            positionMs = 6_600_000L,
            durationMs = 6_780_000L,
        )
        assertTrue(libraryRepository.continueWatching.first().isEmpty())
        assertEquals(1, libraryRepository.history.first().size)
        assertEquals(0L, libraryRepository.getSavedPositionMs(MediaSource.ARCHIVE_MOVIE, "charade_1963"))

        // Clear history clears playback history but leaves Watchlist intact
        libraryRepository.clearHistory()
        assertTrue(libraryRepository.history.first().isEmpty())
        assertEquals(1, libraryRepository.watchlist.first().size)

        // Toggle watchlist off
        val removed = libraryRepository.toggleWatchlist(archiveMovie)
        assertFalse(removed)
        assertTrue(libraryRepository.watchlist.first().isEmpty())
    }
}
