package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The stage is a closed set of config values: the string parses once, at
 * composition, and a typo fails loudly instead of silently degrading into the
 * shipped default.
 */
class RerankStageTest {

    @Test
    fun `every configured name parses to its stage`() {
        assertThat(RerankStage.parse("listwise")).isEqualTo(RerankStage.LISTWISE)
        assertThat(RerankStage.parse("cross")).isEqualTo(RerankStage.CROSS)
        assertThat(RerankStage.parse("cross_then_listwise")).isEqualTo(RerankStage.CROSS_THEN_LISTWISE)
    }

    @Test
    fun `the parse trims and ignores case`() {
        assertThat(RerankStage.parse("  CROSS  ")).isEqualTo(RerankStage.CROSS)
    }

    @Test
    fun `an unknown stage names the allowed values`() {
        assertThatThrownBy { RerankStage.parse("cros") }
            .hasMessageContaining("listwise")
            .hasMessageContaining("cross")
            .hasMessageContaining("cross_then_listwise")
    }
}
