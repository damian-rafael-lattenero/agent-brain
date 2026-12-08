package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The laws of the cross-encoder stage: scores may reorder a WIDER window, the
 * output is the top-k of that order under the product's diversity cap, ties
 * keep the fused order, and a score/hit mismatch is a programmer error — the
 * model may speak, but the selection law stays ours.
 */
class CrossEncoderRerankTest {

    @Test
    fun `scores order the hits highest first`() {
        val ordered = CrossEncoderRerank.select(hits("a", "b", "c"), listOf(0.1, 0.9, 0.5), k = 3)
        assertThat(ordered.map { it.content }).containsExactly("b", "c", "a")
    }

    @Test
    fun `ties keep the fused order`() {
        val ordered = CrossEncoderRerank.select(hits("a", "b", "c"), listOf(0.5, 0.5, 0.9), k = 3)
        assertThat(ordered.map { it.content }).containsExactly("c", "a", "b")
    }

    @Test
    fun `k selects the top scored hits, not the whole window`() {
        val ordered = CrossEncoderRerank.select(hits("a", "b", "c", "d"), listOf(0.1, 0.9, 0.5, 0.3), k = 2)
        assertThat(ordered.map { it.content }).containsExactly("b", "c")
    }

    @Test
    fun `the diversity cap defers a third chunk of one document`() {
        val sameDocument = listOf(
            hit(1, "first", "doc-a"),
            hit(2, "second", "doc-a"),
            hit(3, "third", "doc-a"),
            hit(4, "other", "doc-b"),
        )
        val ordered = CrossEncoderRerank.select(sameDocument, listOf(0.9, 0.8, 0.7, 0.1), k = 3)
        assertThat(ordered.map { it.content }).containsExactly("first", "second", "other")
    }

    @Test
    fun `a score and hit mismatch is rejected`() {
        assertThatThrownBy {
            CrossEncoderRerank.select(hits("a", "b"), listOf(0.5), k = 1)
        }.hasMessageContaining("2 hits, 1 scores")
    }

    @Test
    fun `an empty window is the identity`() {
        assertThat(CrossEncoderRerank.select(emptyList(), emptyList(), k = 5)).isEmpty()
    }

    @Test
    fun `k must be positive`() {
        assertThatThrownBy {
            CrossEncoderRerank.select(hits("a"), listOf(0.5), k = 0)
        }.hasMessageContaining("k must be positive")
    }

    private fun hits(vararg labels: String): List<Hit> =
        labels.mapIndexed { index, label -> hit(index + 1L, label, "doc-$label") }

    private fun hit(id: Long, content: String, uri: String): Hit =
        Hit(ChunkId(id), DocId(id), uri, "t", "h", 0, content, 0.0, null, null)
}
