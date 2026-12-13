package com.example.domain.model

data class PrimaryPlayCta(
    val label: String,
    val progressFraction: Float = 0f,
    val targetSeason: Int? = null,
    val targetEpisode: Int? = null,
    val resumePositionMs: Long = 0L,
    val isResume: Boolean = false,
)

object PlaybackProgressCtaHelper {
    const val MIN_RESUME_POSITION_MS: Long = 10_000L
    const val COMPLETION_THRESHOLD_RATIO: Double = 0.85
    const val MIN_COMPLETION_DURATION_MS: Long = 30_000L

    fun isCompleted(
        positionMs: Long,
        durationMs: Long,
        minDurationMs: Long = MIN_COMPLETION_DURATION_MS,
    ): Boolean {
        if (durationMs < minDurationMs || positionMs <= 0L) return false
        return positionMs.toDouble() / durationMs.toDouble() >= COMPLETION_THRESHOLD_RATIO
    }

    fun remainingMinutes(positionMs: Long, durationMs: Long): Long {
        if (durationMs <= 0L) return 1L
        val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
        return ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
    }

    fun progressFraction(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L || positionMs <= 0L) return 0f
        return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun computeMovieCta(
        positionMs: Long,
        durationMs: Long,
        completed: Boolean = false,
    ): PrimaryPlayCta {
        val reachedDone = completed || isCompleted(positionMs, durationMs)
        if (!reachedDone && positionMs >= MIN_RESUME_POSITION_MS) {
            val label = if (durationMs > 0L) {
                "Resume • ${remainingMinutes(positionMs, durationMs)}m left"
            } else {
                "Resume"
            }
            return PrimaryPlayCta(
                label = label,
                progressFraction = if (durationMs > 0L) progressFraction(positionMs, durationMs).coerceIn(0.03f, 0.98f) else 0.15f,
                resumePositionMs = positionMs,
                isResume = true,
            )
        }
        return PrimaryPlayCta(
            label = "Watch Now",
            progressFraction = 0f,
            resumePositionMs = 0L,
            isResume = false,
        )
    }

    fun computeSeriesCta(
        episodeProgress: Map<Pair<Int, Int>, TvEpisodeProgress>,
        seasons: List<TvSeasonSummary>,
        loadedSeasonEpisodes: List<TvEpisode> = emptyList(),
    ): PrimaryPlayCta {
        val firstSeason = seasons.firstOrNull { it.seasonNumber > 0 }?.seasonNumber
            ?: loadedSeasonEpisodes.firstOrNull()?.seasonNumber
            ?: 1
        val latest = episodeProgress.values.maxByOrNull { it.updatedAt }
            ?: return PrimaryPlayCta(
                label = "Watch Ep 1",
                progressFraction = 0f,
                targetSeason = firstSeason,
                targetEpisode = 1,
                resumePositionMs = 0L,
                isResume = false,
            )

        val multiSeason = seasons.count { it.seasonNumber > 0 } > 1
        val isDone = latest.watched || isCompleted(latest.positionMs, latest.durationMs)
        if (!isDone && latest.positionMs >= MIN_RESUME_POSITION_MS) {
            val epTag = if (multiSeason || latest.seasonNumber > 1) {
                "S${latest.seasonNumber} E${latest.episodeNumber}"
            } else {
                "Ep ${latest.episodeNumber}"
            }
            val label = if (latest.durationMs > 0L) {
                "Resume $epTag • ${remainingMinutes(latest.positionMs, latest.durationMs)}m left"
            } else {
                "Resume $epTag"
            }
            return PrimaryPlayCta(
                label = label,
                progressFraction = if (latest.durationMs > 0L) {
                    progressFraction(latest.positionMs, latest.durationMs).coerceIn(0.03f, 0.98f)
                } else {
                    0.15f
                },
                targetSeason = latest.seasonNumber,
                targetEpisode = latest.episodeNumber,
                resumePositionMs = latest.positionMs,
                isResume = true,
            )
        }

        if (isDone) {
            val (nextSeason, nextEpisode) = resolveNextSeriesEpisode(
                currentSeason = latest.seasonNumber,
                currentEpisode = latest.episodeNumber,
                seasons = seasons,
                loadedSeasonEpisodes = loadedSeasonEpisodes,
            )
            val epTag = if (multiSeason || nextSeason > 1) {
                "S$nextSeason E$nextEpisode"
            } else {
                "Ep $nextEpisode"
            }
            return PrimaryPlayCta(
                label = "Play $epTag",
                progressFraction = 0f,
                targetSeason = nextSeason,
                targetEpisode = nextEpisode,
                resumePositionMs = 0L,
                isResume = false,
            )
        }

        val epTag = if (multiSeason || latest.seasonNumber > 1) {
            "S${latest.seasonNumber} E${latest.episodeNumber}"
        } else {
            "Ep ${latest.episodeNumber}"
        }
        return PrimaryPlayCta(
            label = "Watch $epTag",
            progressFraction = 0f,
            targetSeason = latest.seasonNumber,
            targetEpisode = latest.episodeNumber,
            resumePositionMs = 0L,
            isResume = false,
        )
    }

    fun computeAnimeCta(
        episodeProgress: Map<Int, TvEpisodeProgress>,
        totalEpisodes: Int? = null,
        availableEpisodeNumbers: List<Int> = emptyList(),
    ): PrimaryPlayCta {
        val firstEpisode = availableEpisodeNumbers.minOrNull()?.coerceAtLeast(1) ?: 1
        val latest = episodeProgress.values.maxByOrNull { it.updatedAt }
            ?: return PrimaryPlayCta(
                label = "Watch Ep $firstEpisode",
                progressFraction = 0f,
                targetSeason = 1,
                targetEpisode = firstEpisode,
                resumePositionMs = 0L,
                isResume = false,
            )

        val isDone = latest.watched || isCompleted(latest.positionMs, latest.durationMs)
        if (!isDone && latest.positionMs >= MIN_RESUME_POSITION_MS) {
            val label = if (latest.durationMs > 0L) {
                "Resume Ep ${latest.episodeNumber} • ${remainingMinutes(latest.positionMs, latest.durationMs)}m left"
            } else {
                "Resume Ep ${latest.episodeNumber}"
            }
            return PrimaryPlayCta(
                label = label,
                progressFraction = if (latest.durationMs > 0L) {
                    progressFraction(latest.positionMs, latest.durationMs).coerceIn(0.03f, 0.98f)
                } else {
                    0.15f
                },
                targetSeason = 1,
                targetEpisode = latest.episodeNumber,
                resumePositionMs = latest.positionMs,
                isResume = true,
            )
        }

        if (isDone) {
            val nextCandidate = availableEpisodeNumbers
                .sorted()
                .firstOrNull { it > latest.episodeNumber }
                ?: (latest.episodeNumber + 1)
            val maxEp = totalEpisodes?.takeIf { it > 0 } ?: availableEpisodeNumbers.maxOrNull()
            val targetEp = if (maxEp != null && nextCandidate > maxEp) {
                firstEpisode
            } else {
                nextCandidate
            }
            val label = if (maxEp != null && nextCandidate > maxEp) {
                "Watch Ep $targetEp"
            } else {
                "Play Ep $targetEp"
            }
            return PrimaryPlayCta(
                label = label,
                progressFraction = 0f,
                targetSeason = 1,
                targetEpisode = targetEp,
                resumePositionMs = 0L,
                isResume = false,
            )
        }

        return PrimaryPlayCta(
            label = "Watch Ep ${latest.episodeNumber}",
            progressFraction = 0f,
            targetSeason = 1,
            targetEpisode = latest.episodeNumber,
            resumePositionMs = 0L,
            isResume = false,
        )
    }

    private fun resolveNextSeriesEpisode(
        currentSeason: Int,
        currentEpisode: Int,
        seasons: List<TvSeasonSummary>,
        loadedSeasonEpisodes: List<TvEpisode>,
    ): Pair<Int, Int> {
        val sameSeasonMax = loadedSeasonEpisodes
            .filter { it.seasonNumber == currentSeason }
            .maxOfOrNull { it.episodeNumber }
            ?: seasons.firstOrNull { it.seasonNumber == currentSeason }?.episodeCount?.takeIf { it > 0 }

        if (sameSeasonMax == null || currentEpisode < sameSeasonMax) {
            return currentSeason to (currentEpisode + 1)
        }
        val nextSeason = seasons
            .filter { it.seasonNumber > currentSeason }
            .minByOrNull { it.seasonNumber }
        return if (nextSeason != null) {
            nextSeason.seasonNumber to 1
        } else {
            currentSeason to currentEpisode
        }
    }
}
