package dev.lattenero.brain.rag

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The laws of the listwise rerank stage: the model may speak, but it may
 * only RE-ORDER — [Rerank.apply]'s output is always a permutation of its
 * input, and a verdict that names nothing (or lies) leaves the fused order
 * standing. The eval's graded columns (B1) decide whether the stage helps;
 * these laws pin that it can never hurt by losing a hit.
 */
class RerankLawsTest {

    @Test
    fun `rerank defaults on when a chat is wired and callers can opt out`() {
        assertThat(QueryRequest("q").rerank).isNull()
        assertThat(QueryRequest("q", rerank = false).rerank).isFalse()
        assertThat(QueryRequest("q", rerank = true).rerank).isTrue()
    }

    @Test
    fun `listwise orders a bounded window larger than the public answer`() {
        val policy = RetrievalPolicy()
        assertThat(policy.selectionDepth(5)).isEqualTo(20)
        assertThat(policy.retrievalDepth(5)).isEqualTo(20)
        assertThat(policy.selectionDepth(50)).isEqualTo(50)
        assertThat(RetrievalPolicy(rerankStage = RerankStage.CROSS).selectionDepth(5)).isEqualTo(20)
    }

    @Test
    fun `winner promotion keeps the baseline five except for one outside winner`() {
        val baseline = listOf("a", "b", "c", "d", "e")
        assertThat(Rerank.promoteWinner(listOf("c"), baseline, 5)).containsExactly("c", "a", "b", "d", "e")
        assertThat(Rerank.promoteWinner(emptyList(), baseline, 5)).isEqualTo(baseline)
    }

    @Test
    fun `an outside winner replaces exactly one baseline slot`(): Unit = runBlocking {
        checkAll(100, Arb.list(Arb.int(0..1000), 5..5), Arb.int(1001..2000)) { baseline, winner ->
            val result = Rerank.promoteWinner(listOf(winner), baseline, 5)
            assertThat(result).hasSize(5)
            assertThat(result.first()).isEqualTo(winner)
            assertThat(result.drop(1)).containsExactlyElementsOf(baseline.dropLast(1))
        }
    }

    @Test
    fun `a valid verdict reorders without losing or duplicating a hit`() {
        val hits = listOf("a", "b", "c", "d")
        assertThat(Rerank.apply(listOf(3, 1, 4, 2), hits)).containsExactly("c", "a", "d", "b")
    }

    @Test
    fun `a partial verdict keeps the unnamed hits in their fused order after the prefix`() {
        val hits = listOf("a", "b", "c", "d")
        assertThat(Rerank.apply(listOf(4), hits)).containsExactly("d", "a", "b", "c")
    }

    @Test
    fun `out of range, zero, negative and repeated indices are ignored`() {
        val hits = listOf("a", "b", "c")
        assertThat(Rerank.apply(listOf(0, 9, -1, 2, 2, 3), hits)).containsExactly("b", "c", "a")
    }

    @Test
    fun `a null or empty verdict is the identity — the fused order stands`() {
        val hits = listOf("a", "b", "c")
        assertThat(Rerank.apply(null, hits)).isSameAs(hits)
        assertThat(Rerank.apply(emptyList(), hits)).isSameAs(hits)
    }

    @Test
    fun `the verdict's first valid name is the output's first element`() {
        val hits = listOf("a", "b", "c", "d", "e")
        assertThat(Rerank.apply(listOf(99, 5, 1), hits)).containsExactly("e", "a", "b", "c", "d")
    }

    @Test
    fun `the parse reads the order array and nothing else`() {
        assertThat(Rerank.parseVerdict("""{"order": [3, 1, 2]}""")).containsExactly(3, 1, 2)
        assertThat(Rerank.parseVerdict("""{"order": ["x", 1]}""")).containsExactly(1)
        assertThat(Rerank.parseVerdict("""{"answer": "no order here"}""")).isNull()
        assertThat(Rerank.parseVerdict("not json at all")).isNull()
        assertThat(Rerank.parseVerdict("{}")).isNull()
    }

    @Test
    fun `the user prompt carries full document metadata and caps the snippet`() {
        assertThat(Rerank.SNIPPET_CHARS).isEqualTo(2000)
        val hit = Hit(
            ChunkId(1),
            DocId(1),
            "modules/rag/src/main/kotlin/Rerank.kt",
            "Rerank retrieval stage",
            "root > reranking",
            0,
            "x".repeat(2500),
            0.0,
            null,
            null,
        )
        val prompt = Rerank.userPrompt("why?", listOf(hit))
        assertThat(prompt).contains("QUESTION: why?")
        assertThat(prompt).contains(
            "title=\"Rerank retrieval stage\"",
            "heading=\"root > reranking\"",
            "path=\"modules/rag/src/main/kotlin/Rerank.kt\"",
        )
        val snippet = prompt.lineSequence().first { it.startsWith("1. ") }
        assertThat(snippet.substringAfter(" :: ").length).isLessThanOrEqualTo(Rerank.SNIPPET_CHARS)
    }

    @Test
    fun `a late answer is inside the query-centered window`() {
        val query = "where is the flux capacitor render target"
        val content = "filler ".repeat(500) + "flux capacitor render target lives here"
        assertThat(snippet(query, content)).contains("flux capacitor render target")
    }

    @Test
    fun `a later window with greater lexical coverage beats an early weak match`() {
        val query = "flux capacitor render target"
        val content = "flux appears once. " + "filler ".repeat(500) + "flux capacitor render target"
        assertThat(snippet(query, content)).contains("flux capacitor render target")
    }

    @Test
    fun `an exact version anchors a late window when lexical terms cannot`() {
        val query = "What changed in 2.3.20?"
        val content = "filler ".repeat(500) + "Kotlin 2.3.20 release notes"
        assertThat(snippet(query, content)).contains("Kotlin 2.3.20 release notes")
    }

    @Test
    fun `a tie chooses the earliest window and short content is flattened whole`() {
        val query = "kangaroo"
        val tied = "kangaroo " + "filler ".repeat(500) + "kangaroo"
        assertThat(snippet(query, tied)).startsWith("kangaroo")
        assertThat(Rerank.queryCenteredSnippet("one\ntwo", listOf("missing"), emptyList())).isEqualTo("one two")
    }

    @Test
    fun `no query anchor preserves the prefix fallback`() {
        val content = "abc ".repeat(1000)
        assertThat(snippet("why?", content)).isEqualTo(content.take(Rerank.SNIPPET_CHARS))
    }

    @Test
    fun `every snippet is bounded and short content is unchanged`(): Unit = runBlocking {
        checkAll(100, Arb.int(0..5000)) { length ->
            val content = "x".repeat(length)
            val result = Rerank.queryCenteredSnippet(content, listOf("missing"), emptyList())
            assertThat(result.length).isLessThanOrEqualTo(Rerank.SNIPPET_CHARS)
            if (length <= Rerank.SNIPPET_CHARS) assertThat(result).isEqualTo(content)
        }
    }

    @Test
    fun `diverse selection keeps at most two chunks per uri and fills the rest`() {
        val hits = listOf(
            hit(1, "a"), hit(2, "a"), hit(3, "a"), hit(4, "b"), hit(5, "c"),
        )
        assertThat(selectDiverse(hits, k = 4).map { it.chunkId.value }).containsExactly(1L, 2L, 4L, 5L)
        assertThat(selectDiverse(hits, k = 5).map { it.chunkId.value }).containsExactly(1L, 2L, 4L, 5L, 3L)
    }

    private fun snippet(query: String, content: String): String =
        Rerank.queryCenteredSnippet(content, relaxedTerms(query), ExactQueryTerms.of(query))

    private fun hit(id: Long, uri: String): Hit =
        Hit(ChunkId(id), DocId(id), uri, "t", "h", 0, "content", 0.0, null, null)
}
