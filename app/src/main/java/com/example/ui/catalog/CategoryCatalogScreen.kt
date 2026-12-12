package com.example.ui.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.FriendlyError
import com.example.data.repository.CatalogRepository
import com.example.data.repository.RepoResult
import com.example.data.repository.SearchCategory
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaItem
import com.example.ui.components.FriendlyErrorBanner
import com.example.ui.components.MidnightFloatingHeader
import com.example.ui.components.PosterCard
import com.example.ui.components.ShimmerBox
import com.example.ui.components.pressScaleClickable
import com.example.ui.theme.BrandPrimaryBrush
import com.example.ui.theme.GlassSpecularBorderBrush
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoryCatalogUiState(
    val category: SearchCategory = SearchCategory.MOVIES,
    val selectedLanguage: LanguageFilterOption = LanguageFilterOption.ALL,
    val selectedGenre: GenreFilterOption = GenreFilterOption.ALL,
    val items: List<MediaItem> = emptyList(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val error: FriendlyError? = null,
)

class CategoryCatalogViewModel(
    private val category: SearchCategory,
    private val catalogRepository: CatalogRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CategoryCatalogUiState(category = category))
    val uiState: StateFlow<CategoryCatalogUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    init {
        loadCatalog(userInitiated = false)
    }

    fun selectLanguage(language: LanguageFilterOption) {
        if (_uiState.value.selectedLanguage == language) return
        _uiState.update { it.copy(selectedLanguage = language) }
        loadCatalog(userInitiated = false)
    }

    fun selectGenre(genre: GenreFilterOption) {
        if (_uiState.value.selectedGenre == genre) return
        _uiState.update { it.copy(selectedGenre = genre) }
        loadCatalog(userInitiated = false)
    }

    fun refresh() {
        loadCatalog(userInitiated = true)
    }

    private fun loadCatalog(userInitiated: Boolean) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val current = _uiState.value
            _uiState.update {
                it.copy(
                    isLoading = !userInitiated && it.items.isEmpty(),
                    isRefreshing = userInitiated,
                    error = null,
                )
            }
            val result = catalogRepository.discoverByFilters(
                category = category,
                language = current.selectedLanguage,
                genre = current.selectedGenre,
            )
            when (result) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        items = result.data,
                        isLoading = false,
                        isRefreshing = false,
                        error = null,
                    )
                }
                RepoResult.MissingTmdbKey -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        error = FriendlyError.NETWORK,
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        error = result.error,
                    )
                }
            }
        }
    }

    class Factory(
        private val category: SearchCategory,
        private val catalogRepository: CatalogRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CategoryCatalogViewModel(category, catalogRepository) as T
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryCatalogScreen(
    title: String,
    subtitle: String,
    viewModel: CategoryCatalogViewModel,
    onItemClick: (MediaItem) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenAiringAlerts: () -> Unit,
    onOpenMore: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val isScrolled by remember {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 36
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("category_catalog_${state.category.name.lowercase()}"),
    ) {
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 112.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 74.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "cat_title_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                }

                item(span = { GridItemSpan(maxLineSpan) }, key = "cat_language_pills") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(LanguageFilterOption.entries, key = { "cat_lang_${it.name}" }) { lang ->
                            CatalogFilterPill(
                                label = lang.label,
                                selected = state.selectedLanguage == lang,
                                onClick = { viewModel.selectLanguage(lang) },
                            )
                        }
                    }
                }

                item(span = { GridItemSpan(maxLineSpan) }, key = "cat_genre_pills") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(GenreFilterOption.entries, key = { "cat_genre_${it.name}" }) { genre ->
                            CatalogFilterPill(
                                label = genre.label,
                                selected = state.selectedGenre == genre,
                                onClick = { viewModel.selectGenre(genre) },
                            )
                        }
                    }
                }

                if (state.error != null && state.items.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "cat_error") {
                        FriendlyErrorBanner(
                            messageRes = state.error!!.messageRes,
                            onRetry = viewModel::refresh,
                        )
                    }
                } else if (state.isLoading) {
                    items(9, key = { "cat_skel_$it" }) {
                        Column {
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(176.dp),
                                cornerRadius = 12.dp,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth(0.75f)
                                    .height(12.dp),
                                cornerRadius = 5.dp,
                            )
                        }
                    }
                } else if (state.items.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "cat_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.search_no_results),
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                            )
                        }
                    }
                } else {
                    items(
                        items = state.items,
                        key = { it.mediaKey },
                    ) { item ->
                        PosterCard(
                            item = item,
                            onClick = { onItemClick(item) },
                            width = 114.dp,
                            posterHeight = 171.dp,
                        )
                    }
                }
            }
        }

        MidnightFloatingHeader(
            isScrolled = isScrolled,
            onOpenSearch = onOpenSearch,
            onOpenAiringAlerts = onOpenAiringAlerts,
            onOpenProfileMore = onOpenMore,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun CatalogFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(BrandPrimaryBrush)
                } else {
                    Modifier
                        .background(Color(0xD9121423))
                        .border(1.dp, GlassSpecularBorderBrush, shape)
                },
            )
            .pressScaleClickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else TextSecondary,
        )
    }
}
