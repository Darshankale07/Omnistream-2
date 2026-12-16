package com.example.data.remote.provider

import com.example.domain.model.PlaybackErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private sealed interface RaceWorkerOutcome<out R> {
    data class Completed<out R>(val value: R) : RaceWorkerOutcome<R>
    data object TimedOut : RaceWorkerOutcome<Nothing>
}

/**
 * Shared bounded concurrent race helper with a progressive grace window and overall deadline.
 *
 * Launches one worker per item in [items] on [Dispatchers.IO] bounded by [perItemTimeoutMs].
 * Once [hasSuccess] observes a usable result, remaining in-flight workers get [graceWindowMs]
 * (measured in real wall time via [System.currentTimeMillis]) to also complete before cancelling.
 * If [shouldFinishImmediately] returns `true` for a result, the race stops immediately.
 */
suspend fun <T, R> raceWithGraceWindow(
    items: List<T>,
    perItemTimeoutMs: Long,
    overallTimeoutMs: Long,
    graceWindowMs: Long = 350L,
    hasSuccess: (R) -> Boolean,
    shouldFinishImmediately: (R) -> Boolean = { false },
    worker: suspend (T) -> R,
): List<R> = withContext(Dispatchers.IO) {
    if (items.isEmpty()) return@withContext emptyList()
    val collected = mutableListOf<R>()

    withTimeoutOrNull(overallTimeoutMs.coerceAtLeast(1L)) {
        coroutineScope {
            val channel = Channel<RaceWorkerOutcome<R>>(capacity = items.size)
            val jobs = items.map { item ->
                launch(Dispatchers.IO) {
                    val outcome = try {
                        val value = withTimeoutOrNull(perItemTimeoutMs.coerceAtLeast(1L)) {
                            worker(item)
                        }
                        if (value != null) RaceWorkerOutcome.Completed(value) else RaceWorkerOutcome.TimedOut
                    } catch (ce: CancellationException) {
                        throw ce
                    }
                    channel.trySend(outcome)
                }
            }

            var received = 0
            var graceDeadlineMs: Long? = null
            while (received < items.size) {
                val waitMs = graceDeadlineMs?.let { (it - System.currentTimeMillis()).coerceAtLeast(1L) }
                val outcome = if (waitMs != null) {
                    withTimeoutOrNull(waitMs) { channel.receive() }
                } else {
                    channel.receive()
                } ?: break

                received++
                if (outcome is RaceWorkerOutcome.Completed) {
                    val value = outcome.value
                    collected += value
                    if (shouldFinishImmediately(value)) {
                        break
                    }
                    if (hasSuccess(value) && graceDeadlineMs == null) {
                        graceDeadlineMs = System.currentTimeMillis() + graceWindowMs.coerceAtLeast(1L)
                    }
                }
            }

            jobs.forEach { it.cancel() }
            channel.close()
            coroutineContext.cancelChildren()
        }
    }

    collected
}

/**
 * Selects the highest-signal [PlaybackErrorReason] from a heterogeneous set of provider failures
 * so transient network/block errors are never overwritten by generic `NO_PLAYABLE_STREAM`.
 */
fun prioritizeFailureReason(reasons: Collection<PlaybackErrorReason>): PlaybackErrorReason {
    if (reasons.isEmpty()) return PlaybackErrorReason.NO_PLAYABLE_STREAM
    val priority = listOf(
        PlaybackErrorReason.ANTI_BOT_OR_BLOCKED,
        PlaybackErrorReason.NETWORK_ERROR,
        PlaybackErrorReason.NON_HTTPS_STREAM,
        PlaybackErrorReason.DURATION_MISMATCH,
        PlaybackErrorReason.NSFW_BLOCKED,
        PlaybackErrorReason.WRONG_MEDIATYPE,
        PlaybackErrorReason.NO_PLAYABLE_STREAM,
        PlaybackErrorReason.ID_MISMATCH,
        PlaybackErrorReason.PROVIDER_UNCONFIGURED,
        PlaybackErrorReason.INVALID_SOURCE,
    )
    return priority.firstOrNull { it in reasons } ?: PlaybackErrorReason.NO_PLAYABLE_STREAM
}
