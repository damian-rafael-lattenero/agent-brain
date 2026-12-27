package dev.lattenero.brain.memory

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The pure bounded-retry law for corrections: a judge miss retries only while
 * the attempt budget has room and exhausts at the cap — never one cycle more.
 */
class CorrectionRetryLawsTest {

    /** LAW 1 — exact condition: exhausted iff attemptsSoFar + 1 >= maxAttempts. */
    @Test
    fun `law 1 - exhausted iff the attempt after this miss reaches maxAttempts`() = runBlocking<Unit> {
        checkAll(Arb.int(0, 50), Arb.int(1, 20)) { attemptsSoFar, maxAttempts ->
            val after = attemptsSoFar + 1
            val expected: DegradedDecision = if (after >= maxAttempts) {
                DegradedDecision.Exhausted(after)
            } else {
                DegradedDecision.Retry(after)
            }
            val decision = CorrectionWorker.degradedDecision(attemptsSoFar, maxAttempts)
            assertThat(decision.attemptsAfter).isEqualTo(after)
            assertThat(decision).isEqualTo(expected)
        }
    }

    /** LAW 2 — monotonicity: once exhausted, a higher attempt count never retries again. */
    @Test
    fun `law 2 - once exhausted always exhausted as attempts grow`() = runBlocking<Unit> {
        checkAll(Arb.int(0, 40), Arb.int(0, 40), Arb.int(1, 20)) { a, b, maxAttempts ->
            val lo = minOf(a, b)
            val hi = maxOf(a, b)
            val exhaustedAtLo = CorrectionWorker.degradedDecision(lo, maxAttempts)
                .fold(retry = { false }, exhausted = { true })
            if (exhaustedAtLo) {
                assertThat(CorrectionWorker.degradedDecision(hi, maxAttempts))
                    .isEqualTo(DegradedDecision.Exhausted(hi + 1))
            }
        }
    }

    @Test
    fun `exact boundaries and shared budget with MemoryWorker`() {
        assertThat(CorrectionWorker.degradedDecision(0, 1)).isEqualTo(DegradedDecision.Exhausted(1))
        assertThat(CorrectionWorker.degradedDecision(0, 5)).isEqualTo(DegradedDecision.Retry(1))
        assertThat(CorrectionWorker.degradedDecision(3, 5)).isEqualTo(DegradedDecision.Retry(4))
        assertThat(CorrectionWorker.degradedDecision(4, 5)).isEqualTo(DegradedDecision.Exhausted(5))
        assertThat(CorrectionParams.DEFAULT_MAX_ATTEMPTS).isEqualTo(WorkerParams.DEFAULT_MAX_ATTEMPTS)
    }

    @Test
    fun `status wires round-trip and include no-rule`() {
        CorrectionStatus.entries.forEach { status ->
            assertThat(CorrectionStatus.parse(status.wire)).isEqualTo(status)
        }
        assertThat(CorrectionStatus.parse("no-rule")).isEqualTo(CorrectionStatus.NO_RULE)
        assertThat(CorrectionStatus.parse("not-a-status")).isNull()
    }
}
