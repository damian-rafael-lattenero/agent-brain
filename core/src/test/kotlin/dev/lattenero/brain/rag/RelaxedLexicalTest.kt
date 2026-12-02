package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The relaxed candidate leg is a pure value: lowercase alphanumeric terms,
 * duplicate-free, bounded, joined with OR. The laws pin the two failures the
 * strict FTS leg cannot express — punctuation-tolerant splitting and a query
 * with one absent word still naming the terms it does have.
 */
class RelaxedLexicalTest {

    @Test
    fun `a natural question becomes an OR of its content terms`() {
        assertThat(relaxedTsQuery("How long is a memory's half-life by default?"))
            .isEqualTo("long | memory | half | life | default")
    }

    @Test
    fun `case, underscores and punctuation do not change the term set`() {
        assertThat(relaxedTsQuery("MEMORY_HALF_LIFE_DAYS, default!"))
            .isEqualTo("memory | half | life | days | default")
    }

    @Test
    fun `duplicates collapse and an empty query stays empty`() {
        assertThat(relaxedTsQuery("timeout timeout TIMEOUT")).isEqualTo("timeout")
        assertThat(relaxedTsQuery("!!! ...")).isEmpty()
        assertThat(relaxedTsQuery("   ")).isEmpty()
    }

    @Test
    fun `coverage counts terms present as whole tokens`() {
        val terms = relaxedTerms("How long is a memory's half-life by default?")
        assertThat(lexicalCoverage("\"memory_half_life_days\" to 30, default", terms)).isEqualTo(4)
        assertThat(lexicalCoverage("memories and lifetime defaults", terms)).isZero()
    }

    @Test
    fun `the term list is bounded`() {
        val terms = (1..40).joinToString(" ") { "term$it" }
        assertThat(relaxedTsQuery(terms).split(" | ")).hasSize(32)
    }
}
