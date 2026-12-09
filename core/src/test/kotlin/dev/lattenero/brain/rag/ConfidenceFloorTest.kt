package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The confidence floor's own law, calibrated on 68 real queries (2026-12-09):
 * out-of-domain questions peak at 0.86 only when the judge misgraded them,
 * in-domain ones start at 0.513, and the floor at 0.50 flags 49/51 of the
 * judge-marked no-relevant rows with 0/17 false positives.
 */
class ConfidenceFloorTest {

    @Test
    fun `the floor admits at and above it, refuses below and without a vector`() {
        assertThat(RagService.CONFIDENCE_FLOOR).isEqualTo(0.50)
        assertThat(isRelevant(0.86)).isTrue()
        assertThat(isRelevant(0.50)).isTrue()
        assertThat(isRelevant(0.4999)).isFalse()
        assertThat(isRelevant(0.20)).isFalse()
        assertThat(isRelevant(null)).isFalse()
    }
}
