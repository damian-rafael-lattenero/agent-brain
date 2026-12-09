package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The laws of the exact-name promotion (dev-120: `SwitchKnob.spelling`,
 * `htmlRich`, `evalMatrix` are named verbatim and the served #1 was prose).
 * The safety laws matter more than the lift: the top already carrying a name,
 * or two carriers, must leave the reranker's order untouched — a blanket rule
 * would have promoted the wrong file for `evalMatrix` (the class) and
 * `bytes_length` (the command's own reference page).
 */
class ExactNamePromotionTest {

    private fun hit(uri: String, content: String = "", ordinal: Int = 0): Hit = Hit(
        chunkId = ChunkId(ordinal.toLong()),
        docId = DocId(ordinal.toLong()),
        uri = uri,
        title = uri.substringAfterLast('/'),
        heading = uri.substringAfterLast('/'),
        ordinal = ordinal,
        content = content,
        score = 1.0,
        vectorRank = null,
        textRank = null,
    )

    @Test
    fun `a unique carrier replaces a top that does not carry the name`() {
        val hits = listOf(
            hit("answers/poll-spelling.md", "the accepted spellings of the knob"),
            hit("bus/EventBusKnob.kt", "class SwitchKnob { fun spelling() }", ordinal = 1),
            hit("other/metrics.md", "unrelated", ordinal = 2),
        )
        val promoted = ExactNamePromotion.promote("What does SwitchKnob.spelling accept?", hits)
        assertThat(promoted.map { it.uri }).containsExactly(
            "bus/EventBusKnob.kt",
            "answers/poll-spelling.md",
            "other/metrics.md",
        )
        assertThat(promoted.map { it.chunkId }).containsExactlyInAnyOrderElementsOf(hits.map { it.chunkId })
    }

    @Test
    fun `a top that already carries the name keeps its place`() {
        val hits = listOf(
            hit("bus/EvalMatrix.kt", "fun evalMatrix writes the report", ordinal = 0),
            hit("core/Main.kt", "calls evalMatrix(outDir)", ordinal = 1),
        )
        assertThat(ExactNamePromotion.promote("What does evalMatrix write?", hits)).isEqualTo(hits)
    }

    @Test
    fun `two carriers are ambiguous and the order stands`() {
        val hits = listOf(
            hit("a/prose.md", "explains htmlRich", ordinal = 0),
            hit("b/RichRequest.kt", "fun htmlRich()", ordinal = 1),
        )
        assertThat(ExactNamePromotion.promote("What does htmlRich do?", hits)).isEqualTo(hits)
    }

    @Test
    fun `no carrier and no tokens both leave the order alone`() {
        val hits = listOf(hit("a/one.md", "no names here"), hit("b/two.md", "nor here", ordinal = 1))
        assertThat(ExactNamePromotion.promote("What is the common parent class?", hits)).isEqualTo(hits)
        assertThat(ExactNamePromotion.promote("What does MissingNameX do?", hits)).isEqualTo(hits)
    }

    @Test
    fun `a name in the file name alone is enough`() {
        val hits = listOf(
            hit("docs/native-faq.md", "an entry point is mentioned", ordinal = 0),
            hit("docs/EventBusKnob.kt", "struct Knob", ordinal = 1),
        )
        val promoted = ExactNamePromotion.promote("Where is EventBusKnob defined?", hits)
        assertThat(promoted.first().uri).isEqualTo("docs/EventBusKnob.kt")
        assertThat(promoted).hasSize(2)
    }
}
