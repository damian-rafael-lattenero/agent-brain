package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class HyDeTest {
    @Test
    fun `a bounded passage is read from the schema-shaped answer`() {
        val passage = HyDe.parse("""{"passage":"  The migrator takes advisory lock 727001. It runs $MAX_SAFE migrations in order. "}""")

        assertThat(passage).isEqualTo("The migrator takes advisory lock 727001. It runs $MAX_SAFE migrations in order.")
    }

    @Test
    fun `blank truncated malformed and oversized answers never become a leg`() {
        assertThat(HyDe.parse("""{"passage":"   "}""")).isNull()
        assertThat(HyDe.parse("""{"passage":"a short but plausible passage about the deployment"}""", truncated = true)).isNull()
        assertThat(HyDe.parse("not json")).isNull()
        assertThat(HyDe.parse("""{"other":"missing passage"}""")).isNull()
        assertThat(HyDe.parse("""{"passage":"${"word ".repeat(400)}"}""")).isNull()
    }

    @Test
    fun `the prompt asks for document-shaped English and keeps the query bounded`() {
        val query = "q".repeat(HyDe.MAX_QUERY_CHARS + 100)
        assertThat(HyDe.userPrompt(query)).hasSizeLessThanOrEqualTo(HyDe.MAX_QUERY_CHARS + 7)
        assertThat(HyDe.systemPrompt())
            .contains("hypothetical documentation passage")
            .contains("identifiers")
            .contains("English")
    }

    companion object {
        private const val MAX_SAFE = 3
    }
}
