package com.example.ui.clips

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.RecommendationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ClipsUiState(
    val clips: List<ShortClipItem> = emptyList(),
    val isLoading: Boolean = true,
    val hasError: Boolean = false,
    val isMuted: Boolean = false,
    val likedClipIds: Set<String> = emptySet(),
    val userReviewsByClipId: Map<String, List<ClipReviewItem>> = emptyMap(),
)

class ClipsViewModel(
    private val clipsRepository: ClipsRepository,
    private val recommendationRepository: RecommendationRepository? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ClipsUiState())
    val uiState: StateFlow<ClipsUiState> = _uiState.asStateFlow()

    init {
        loadClips()
    }

    fun loadClips() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, hasError = false) }
            val loaded = runCatching { clipsRepository.fetchClips() }.getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    clips = loaded,
                    isLoading = false,
                    hasError = loaded.isEmpty(),
                )
            }
        }
    }

    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
    }

    fun toggleLike(clip: ShortClipItem) {
        val alreadyLiked = clip.id in _uiState.value.likedClipIds
        _uiState.update { state ->
            val next = if (alreadyLiked) state.likedClipIds - clip.id else state.likedClipIds + clip.id
            state.copy(likedClipIds = next)
        }
        if (!alreadyLiked) {
            viewModelScope.launch {
                recommendationRepository?.recordClipLike(clipId = clip.id, tags = clip.tags)
            }
        }
    }

    fun markLikedFromDoubleTap(clip: ShortClipItem) {
        if (clip.id in _uiState.value.likedClipIds) return
        toggleLike(clip)
    }

    fun addReview(clipId: String, comment: String, rating: Int = 5) {
        val clean = comment.trim().take(280)
        if (clean.isBlank()) return
        val newEntry = ClipReviewItem(
            id = "rev_${System.currentTimeMillis()}",
            author = "You",
            rating = rating.coerceIn(1, 5),
            comment = clean,
            timestampLabel = "Just now",
        )
        _uiState.update { state ->
            val current = state.userReviewsByClipId[clipId].orEmpty()
            state.copy(userReviewsByClipId = state.userReviewsByClipId + (clipId to (listOf(newEntry) + current)))
        }
    }

    fun reviewsForClip(clip: ShortClipItem): List<ClipReviewItem> {
        val user = _uiState.value.userReviewsByClipId[clip.id].orEmpty()
        val highlights = listOf(
            ClipReviewItem(
                id = "hl_1_${clip.id}",
                author = "Cinema Fan",
                rating = 5,
                comment = "Love the atmosphere and visual pacing in ${clip.title}.",
                timestampLabel = "Popular",
            ),
            ClipReviewItem(
                id = "hl_2_${clip.id}",
                author = "Viewer Spotlight",
                rating = 4,
                comment = "Added this straight to my watchlist after this preview.",
                timestampLabel = "Recent",
            ),
        )
        return user + highlights
    }

    class Factory(
        private val clipsRepository: ClipsRepository,
        private val recommendationRepository: RecommendationRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ClipsViewModel(
                clipsRepository = clipsRepository,
                recommendationRepository = recommendationRepository,
            ) as T
    }
}
