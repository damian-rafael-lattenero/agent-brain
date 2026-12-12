package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.MaxFailures
import kap.RetryAfter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The read path's ONE law: a transient provider failure is retried INSIDE the
 * call (the 2026-12-12 sentinel flap: a remote 429 became "memory down"), and
 * a provider that keeps failing surfaces its last error after the attempts.
 */
class ResilientEmbeddingProviderTest {
    private class ScriptedProvider(private val failFirst: Int) : BaseProvider() {
        override val name = "scripted"
        override val model = "scripted-model"
        override val dim = 8
        val calls = AtomicInteger()
        private val inner = FakeProvider(dim)

        override suspend fun embedAll(texts: List<String>): List<FloatArray> {
            val n = calls.incrementAndGet()
            if (n <= failFirst) throw ProviderUnavailable("overloaded $n")
            return inner.embed(texts)
        }
    }

    private fun resilient(
        delegate: EmbeddingProvider,
        attempts: Int = 3,
    ): ResilientEmbeddingProvider = ResilientEmbeddingProvider(
        delegate = delegate,
        timeout = 1.seconds,
        breaker = CircuitBreaker(maxFailures = MaxFailures(100), retryAfter = RetryAfter(1.minutes)),
        attempts = attempts,
        backoffBase = 10.milliseconds,
    )

    @Test
    fun `one transient failure is absorbed inside the call`() = runTest {
        val flaky = ScriptedProvider(failFirst = 1)
        assertThat(resilient(flaky).embed(listOf("x"))).hasSize(1)
        assertThat(flaky.calls.get()).isEqualTo(2)
    }

    @Test
    fun `exhausted attempts surface the last provider error`() = runTest {
        val dead = ScriptedProvider(failFirst = 99)
        assertThatThrownBy { runBlocking { resilient(dead, attempts = 2).embed(listOf("x")) } }
            .hasMessageContaining("overloaded 2")
        assertThat(dead.calls.get()).isEqualTo(2)
    }

    @Test
    fun `identity and readiness delegate to the wrapped provider`() {
        val fake = FakeProvider(8)
        val wrapped = resilient(fake)
        assertThat(wrapped.model).isEqualTo(fake.model)
        assertThat(wrapped.name).isEqualTo(fake.name)
        assertThat(wrapped.dim).isEqualTo(fake.dim)
    }
}
