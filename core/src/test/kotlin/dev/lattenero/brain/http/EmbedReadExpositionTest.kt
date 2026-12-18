package dev.lattenero.brain.http

import dev.lattenero.brain.embeddings.EmbedReadMetrics
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The embed read-path metrics are a pure projection of the bounded snapshot. */
class EmbedReadExpositionTest {
    @Test
    fun `embed read families project counters and latency quantiles`() {
        val text = renderMetrics(
            MetricsSnapshot(
                embedRead = EmbedReadMetrics(
                    calls = 12,
                    failures = 2,
                    timeouts = 1,
                    p50Ms = 1_234,
                    p95Ms = 8_876,
                ),
            ),
        )
        assertThat(text).contains("brain_embed_read_calls_total 12")
        assertThat(text).contains("brain_embed_read_failures_total 2")
        assertThat(text).contains("brain_embed_read_timeouts_total 1")
        assertThat(text).contains("brain_embed_read_p50_seconds 1.234")
        assertThat(text).contains("brain_embed_read_p95_seconds 8.876")
    }

    @Test
    fun `an empty window omits latency gauges but keeps zero counters`() {
        val text = renderMetrics(MetricsSnapshot(embedRead = EmbedReadMetrics()))
        assertThat(text).contains("brain_embed_read_calls_total 0")
        assertThat(text).contains("brain_embed_read_timeouts_total 0")
        assertThat(text).doesNotContain("brain_embed_read_p50_seconds")
        assertThat(text).doesNotContain("brain_embed_read_p95_seconds")
    }
}
