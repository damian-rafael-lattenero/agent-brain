package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * QuerySource's laws (the honest usage log): parse is TOTAL — a missing or
 * unknown header word is a REAL caller ([QuerySource.Agent]), never an
 * excluded source, so a caller typo can never hide traffic from the usage
 * eval. The wire words round-trip; case and padding are noise.
 */
class QuerySourceLawsTest {

    @Test
    fun `parse is total - missing or unknown words are agents`() {
        assertThat(QuerySource.parse(null)).isEqualTo(QuerySource.Agent)
        assertThat(QuerySource.parse("")).isEqualTo(QuerySource.Agent)
        assertThat(QuerySource.parse("   ")).isEqualTo(QuerySource.Agent)
        assertThat(QuerySource.parse("garbage")).isEqualTo(QuerySource.Agent)
        assertThat(QuerySource.parse("PROBE-EXTRA")).isEqualTo(QuerySource.Agent)
    }

    @Test
    fun `the wire words round-trip and nothing else parses to an excluded source`() {
        assertThat(QuerySource.parse("probe")).isEqualTo(QuerySource.Probe)
        assertThat(QuerySource.parse("eval")).isEqualTo(QuerySource.Eval)
        assertThat(QuerySource.parse("agent")).isEqualTo(QuerySource.Agent)
        assertThat(QuerySource.parse("  Probe ")).isEqualTo(QuerySource.Probe)
    }
}
