package dev.lattenero.brain.rag

import dev.lattenero.brain.embeddings.ProviderUnavailable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/** The leg fanout is bounded and ordered by declaration, never by completion. */
@OptIn(ExperimentalCoroutinesApi::class)
class LegFanoutTest {

    @Test
    fun `four delayed legs take two slots, not sequential or unbounded time`() = runTest {
        val legs = fourLegs()
        val start = currentTime

        val result = retrieveBaseLegs(legs, concurrency = 2) { _, _ ->
            delay(50)
            emptyList()
        }

        assertThat(result).isEmpty()
        assertThat(currentTime - start).isEqualTo(100)
    }

    @Test
    fun `reverse completion preserves the declared leg order`() = runTest {
        val legs = fourLegs()

        val result = retrieveBaseLegs(legs, concurrency = 4) { role, text ->
            delay((4 - text.substring(1).toInt()) * 10L)
            listOf(LegHits(role, text, emptyList()))
        }

        val expected = (listOf(legs.primary) + legs.extras).mapIndexed { index, text -> legs.roleAt(index) to text }
        assertThat(result.map { it.role to it.text }).isEqualTo(expected)
    }

    @Test
    fun `a failed base leg propagates and its admitted sibling is cancelled`() {
        val cancelled = AtomicInteger()
        val siblingAdmitted = CompletableDeferred<Unit>()

        assertThatThrownBy {
            runBlocking {
                retrieveBaseLegs(fourLegs(), concurrency = 2) { _, text ->
                    if (text == "q0") {
                        siblingAdmitted.await()
                        throw ProviderUnavailable("scripted leg failure")
                    }
                    siblingAdmitted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.incrementAndGet()
                    }
                }
            }
        }.isInstanceOf(ProviderUnavailable::class.java).hasMessage("scripted leg failure")
        assertThat(cancelled.get()).isEqualTo(1)
    }

    @Test
    fun `caller cancellation reaches both admitted legs`() = runTest {
        val admitted = AtomicInteger()
        val cancelled = AtomicInteger()
        val bothAdmitted = CompletableDeferred<Unit>()
        val job = launch {
            retrieveBaseLegs(fourLegs(), concurrency = 2) { _, _ ->
                if (admitted.incrementAndGet() == 2) bothAdmitted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.incrementAndGet()
                }
            }
        }

        bothAdmitted.await()
        job.cancelAndJoin()

        assertThat(cancelled.get()).isEqualTo(2)
    }

    @Test
    fun `a non-positive bound is rejected before any retrieval`() {
        val calls = AtomicInteger()
        assertThatThrownBy {
            runBlocking {
                retrieveBaseLegs(fourLegs(), concurrency = 0) { _, _ ->
                    calls.incrementAndGet()
                    emptyList()
                }
            }
        }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("positive")
        assertThat(calls.get()).isZero()
    }

    private fun fourLegs(): QueryExpansion.Legs = QueryExpansion.Legs(
        primary = "q0",
        extras = listOf("q1", "q2", "q3"),
        roles = listOf(
            QueryExpansion.LegRole.ORIGINAL,
            QueryExpansion.LegRole.RESTATEMENT,
            QueryExpansion.LegRole.SYNONYM,
            QueryExpansion.LegRole.SUB_QUERY,
        ),
    )
}
