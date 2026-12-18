package dev.lattenero.brain.embeddings

import kotlinx.serialization.Serializable
import kotlin.math.ceil

/** One snapshot of read-path embedding calls: process totals plus nearest-rank latency of the recent window. */
@Serializable
data class EmbedReadMetrics(
    val calls: Long = 0,
    val failures: Long = 0,
    val timeouts: Long = 0,
    val p50Ms: Long? = null,
    val p95Ms: Long? = null,
)

/**
 * Pure bounded accumulator: process-lifetime call/failure/timeout counts and
 * the last [WINDOW] call durations, so percentiles stay observable without
 * unbounded history. One [kap.SyncCell] in the provider owns this value.
 */
internal data class EmbedReadWindow(
    val recentMs: List<Long> = emptyList(),
    val calls: Long = 0,
    val failures: Long = 0,
    val timeouts: Long = 0,
) {
    fun record(durationMs: Long, failed: Boolean, timedOut: Boolean): EmbedReadWindow = copy(
        recentMs = (recentMs + durationMs).takeLast(WINDOW),
        calls = calls + 1,
        failures = failures + if (failed) 1 else 0,
        timeouts = timeouts + if (timedOut) 1 else 0,
    )

    fun snapshot(): EmbedReadMetrics = EmbedReadMetrics(
        calls = calls,
        failures = failures,
        timeouts = timeouts,
        p50Ms = percentile(P50),
        p95Ms = percentile(P95),
    )

    private fun percentile(percentile: Double): Long? {
        if (recentMs.isEmpty()) return null
        val sorted = recentMs.sorted()
        val rank = ceil(percentile / PERCENT * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private companion object {
        const val WINDOW = 512
        const val P50 = 50.0
        const val P95 = 95.0
        const val PERCENT = 100.0
    }
}
