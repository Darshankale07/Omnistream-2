package com.example.ui

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.core.AppContainer
import com.example.ui.components.MidnightFloatingHeader
import com.example.ui.navigation.MidnightGlassBottomBar
import com.example.ui.navigation.MidnightNavTabItem
import com.example.ui.navigation.OmniRoutes
import com.example.ui.search.SearchResultTab
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.OmniIcons
import com.example.ui.theme.OmniStreamTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MidnightGlassUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `midnight glass bottom bar renders Home Movies Series Anime More tabs and switches selection`() {
        val tabs = listOf(
            MidnightNavTabItem(OmniRoutes.HOME, R.string.nav_home, Icons.Filled.Home, "nav_tab_home"),
            MidnightNavTabItem(OmniRoutes.MOVIES, R.string.nav_movies, OmniIcons.Movie, "nav_tab_movies"),
            MidnightNavTabItem(OmniRoutes.SERIES, R.string.nav_series, OmniIcons.TvSeries, "nav_tab_series"),
            MidnightNavTabItem(OmniRoutes.ANIME, R.string.nav_anime, OmniIcons.AnimeSpark, "nav_tab_anime"),
            MidnightNavTabItem(OmniRoutes.MORE, R.string.nav_more, OmniIcons.MoreGrid, "nav_tab_more"),
        )
        var currentRoute by mutableStateOf(OmniRoutes.HOME)

        composeTestRule.setContent {
            OmniStreamTheme {
                MidnightGlassBottomBar(
                    tabs = tabs,
                    currentRoute = currentRoute,
                    onSelectTab = { currentRoute = it },
                )
            }
        }

        composeTestRule.onNodeWithTag("nav_tab_home").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_movies").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_series").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_anime").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_more").assertIsDisplayed()

        composeTestRule.onNodeWithTag("nav_tab_movies").performClick()
        assertEquals(OmniRoutes.MOVIES, currentRoute)

        composeTestRule.onNodeWithTag("nav_tab_series").performClick()
        assertEquals(OmniRoutes.SERIES, currentRoute)

        composeTestRule.onNodeWithTag("nav_tab_anime").performClick()
        assertEquals(OmniRoutes.ANIME, currentRoute)

        composeTestRule.onNodeWithTag("nav_tab_more").performClick()
        assertEquals(OmniRoutes.MORE, currentRoute)
    }

    @Test
    fun `midnight floating header triggers search airing schedule and more actions`() {
        var searchClicked = false
        var bellClicked = false
        var profileClicked = false

        composeTestRule.setContent {
            OmniStreamTheme {
                MidnightFloatingHeader(
                    isScrolled = false,
                    onOpenSearch = { searchClicked = true },
                    onOpenAiringAlerts = { bellClicked = true },
                    onOpenProfileMore = { profileClicked = true },
                )
            }
        }

        composeTestRule.onNodeWithText("Omnistream").assertIsDisplayed()
        composeTestRule.onNodeWithTag("top_bar_search_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("top_bar_alerts_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("top_bar_profile_button").assertIsDisplayed().performClick()

        assertTrue(searchClicked)
        assertTrue(bellClicked)
        assertTrue(profileClicked)
    }

    @Test
    fun `more hub displays library card quick actions grouped settings and no dummy login`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val container = AppContainer(context)
        val viewModel = SettingsViewModel(container)
        var openedLibrary = false
        var openedHistory = false
        var openedMyList = false
        var openedDownloads = false
        var openedSchedule = false

        composeTestRule.setContent {
            OmniStreamTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    isRootTab = true,
                    onOpenAiringSchedule = { openedSchedule = true },
                    onOpenLibrary = { openedLibrary = true },
                    onOpenWatchHistory = { openedHistory = true },
                    onOpenMyList = { openedMyList = true },
                    onOpenDownloads = { openedDownloads = true },
                )
            }
        }

        composeTestRule.onNodeWithTag("more_hub_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("more_library_summary_card").assertIsDisplayed().performClick()
        assertTrue(openedLibrary)

        composeTestRule.onNodeWithTag("more_quick_history").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("more_quick_my_list").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("more_quick_downloads").assertIsDisplayed().performClick()
        assertTrue(openedHistory)
        assertTrue(openedMyList)
        assertTrue(openedDownloads)

        composeTestRule.onNodeWithTag("settings_row_airing_schedule").performClick()
        assertTrue(openedSchedule)

        // Verify zero dummy login / sign-out controls exist
        assertTrue(
            composeTestRule.onAllNodesWithText("Sign out", substring = true, ignoreCase = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // Open Appearance sub-screen and verify Pure AMOLED switch
        composeTestRule.onNodeWithTag("settings_list").performScrollToKey("more_group_preferences")
        composeTestRule.onNodeWithTag("settings_row_appearance").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("settings_amoled_switch").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()

        // Open Advanced (Developer) sub-screen cleanly
        composeTestRule.onNodeWithTag("settings_list").performScrollToKey("more_group_safety")
        composeTestRule.onNodeWithTag("settings_row_advanced_tech").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("settings_advanced_screen").assertIsDisplayed()
    }

    @Test
    fun `search result tabs expose All Movies Series Anime and Free`() {
        val labels = SearchResultTab.entries.map { it.label }
        assertEquals(listOf("All", "Movies", "Series", "Anime", "Free"), labels)
    }
}
