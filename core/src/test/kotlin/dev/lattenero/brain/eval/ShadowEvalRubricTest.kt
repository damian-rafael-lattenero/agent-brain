package dev.lattenero.brain.eval

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The shadow rubric follows the house English law (AGENTS.md §1–§2): English
 * conversation and Done / Pending / Next step for a long task's close — never
 * Spanish headings, and the judge's reason comes back in English.
 */
class ShadowEvalRubricTest {
    @Test
    fun `rubric prompts in English and asks for Done Pending Next step headings`() {
        val prompt = ShadowEval.SYSTEM
        assertThat(prompt).contains("(English, technical owner)")
        assertThat(prompt).contains("Done / Pending / Next step")
        assertThat(prompt).contains("reason")
        assertThat(prompt).contains("(one short line, English)")
        assertThat(prompt).doesNotContain("Spanish")
        assertThat(prompt).doesNotContain("hecho/pendiente/siguiente")
        assertThat(prompt).doesNotContain("hecho / pendiente / siguiente")
    }
}
