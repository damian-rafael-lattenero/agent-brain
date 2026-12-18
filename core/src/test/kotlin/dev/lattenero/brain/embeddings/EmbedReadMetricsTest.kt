package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.KapTimeoutException
import kap.MaxFailures
import kap.RetryAfter
import kap.Timeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The read-path embedding stats: bounded window, nearest-rank quantiles, and outcome counts. */
class EmbedReadMetricsTest {
    @Test
    fun `the window records counts and nearest-rank percentiles`() {
        val empty = EmbedReadWindow().snapshot()
        assertThat(empty.calls).isZero()
        assertThat(empty.p50Ms).isNull()
        val window = listOf(100L, 200L, 300L).fold(EmbedReadWindow()) { state, duration ->
            state.record(duration, failed = false, timedOut = false)
        }
        val snapshot = window.snapshot()
        assertThat(snapshot.calls).isEqualTo(3)
        assertThat(snapshot.p50Ms).isEqualTo(200)
        assertThat(snapshot.p95Ms).isEqualTo(300)
        val failures = window.record(400, failed = true, timedOut = true).snapshot()
        assertThat(failures.failures).isEqualTo(1)
        assertThat(failures.timeouts).isEqualTo(1)
    }

    @Test
    fun `the window keeps the last 512 latencies`() {
        val window = (1..600).fold(EmbedReadWindow()) { state, i ->
            state.record(i.toLong(), failed = false, timedOut = false)
        }
        val snapshot = window.snapshot()
        assertThat(snapshot.calls).isEqualTo(600)
        assertThat(snapshot.p50Ms).isEqualTo(344)
        assertThat(snapshot.p95Ms).isEqualTo(575)
    }

    @Test
    fun `the provider records success and timeout outcomes`() {
        runBlocking {
            val healthy = FakeProvider(8)
            val resilient = ResilientEmbeddingProvider(
                delegate = healthy,
                timeout = 1.seconds,
                breaker = CircuitBreaker(maxFailures = MaxFailures(10), retryAfter = RetryAfter(1.minutes)),
                attempts = 1,
                backoffBase = 1.milliseconds,
            )
            resilient.embed(listOf("x"))
            val ok = resilient.stats()
            assertThat(ok.calls).isEqualTo(1)
            assertThat(ok.failures).isZero()
            assertThat(ok.timeouts).isZero()
            assertThat(ok.p50Ms).isNotNull()

            val slow = object : BaseProvider() {
                override val name = "slow"
                override val model = "slow-model"
                override val dim = 8
                override suspend fun embedAll(texts: List<String>): List<FloatArray> {
                    delay(200.milliseconds)
                    return FakeProvider(dim).embed(texts)
                }
            }
            val timingOut = ResilientEmbeddingProvider(
                delegate = slow,
                timeout = 10.milliseconds,
                breaker = CircuitBreaker(maxFailures = MaxFailures(10), retryAfter = RetryAfter(1.minutes)),
                attempts = 1,
                backoffBase = 1.milliseconds,
            )
            assertThatThrownBy { runBlocking { timingOut.embed(listOf("x")) } }
                .hasMessageContaining("timed out")
            val stats = timingOut.stats()
            assertThat(stats.calls).isEqualTo(1)
            assertThat(stats.failures).isEqualTo(1)
            assertThat(stats.timeouts).isEqualTo(1)
            assertThat(classifyProviderFailure(KapTimeoutException(Timeout(1.seconds))).isTimeout).isTrue()
            assertThat(classifyProviderFailure(ProviderException("bad key")).isTimeout).isFalse()
        }
    }
}
