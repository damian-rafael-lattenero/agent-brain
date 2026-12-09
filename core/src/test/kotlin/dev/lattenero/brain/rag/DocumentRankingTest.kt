package dev.lattenero.brain.rag

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The document-first laws: a document gets one vote per leg, not one per
 * chunk; selection returns distinct documents first; a chunk's query coverage
 * decides which snippet represents its document.
 */
class DocumentRankingTest {

    @Test
    fun `stronger fused evidence survives arbitrary prose coverage`(): Unit = runBlocking {
        checkAll(100, Arb.int(0..3), Arb.int(4..10)) { directCoverage, genericCoverage ->
            val query = "What does the Application.ktorTracer() extension function return?"
            val direct = candidate(10, 0.9, scored(1, "fun Application.ktorTracer(): KapTracer", 0.9))
            val generic = candidate(20, 0.8, scored(2, "An extension function can return a value", 0.8))
            val selected = DocumentSelection.select(
                listOf(generic, direct),
                k = 1,
                terms = relaxedTerms(QueryExpansion.coverageText(query)),
                coverage = mapOf(DocId(10) to directCoverage, DocId(20) to genericCoverage),
                exactTerms = ExactQueryTerms.of(query),
            )
            assertThat(selected.single().docId).isEqualTo(DocId(10))
        }
    }

    @Test
    fun `a document is scored by its best rank per leg, not by its chunk count`() {
        val found = listOf(
            leg("original", hit(1, 10, "a"), hit(2, 10, "b"), hit(3, 20, "c")),
            leg("restated", hit(4, 20, "c"), hit(5, 30, "d")),
        )
        val scores = found.flatMap { it.hits }.associate { it.chunkId to 0.0 }
        val ranked = DocumentFusion.rank(found, scores)
        assertThat(ranked.map { it.docId.value }).containsExactly(20L, 10L, 30L)
        assertThat(ranked.first { it.docId == DocId(10) }.chunks).hasSize(2)
    }

    @Test
    fun `selection returns one chunk per document before any second chunk`() {
        val candidates = listOf(
            candidate(10, 0.9, scored(1, "a", 0.9), scored(2, "a2", 0.8), scored(3, "a3", 0.7)),
            candidate(20, 0.8, scored(4, "b", 0.8)),
            candidate(30, 0.7, scored(5, "c", 0.7)),
        )
        val selected = DocumentSelection.select(candidates, k = 3, terms = emptyList(), coverage = emptyMap())
        assertThat(selected.map { it.docId.value }).containsExactly(10L, 20L, 30L)
        assertThat(selected.map { it.docId }.distinct()).hasSize(3)
    }

    @Test
    fun `query coverage picks the chunk that carries the term`() {
        val candidates = listOf(
            candidate(10, 0.9, scored(1, "generic", 0.9), scored(2, "default 30", 0.5)),
        )
        val selected = DocumentSelection.select(candidates, k = 1, terms = listOf("default"), coverage = mapOf(DocId(10) to 1))
        assertThat(selected.single().chunkId.value).isEqualTo(2L)
    }

    @Test
    fun `a second chunk appears only when there are not enough documents`() {
        val twoDocs = listOf(
            candidate(10, 0.9, scored(1, "a", 0.9), scored(2, "a2", 0.5)),
            candidate(20, 0.8, scored(3, "b", 0.8)),
        )
        assertThat(DocumentSelection.select(twoDocs, 2, listOf("a2"), emptyMap()).map { it.chunkId.value })
            .containsExactly(2L, 3L)

        val oneDoc = listOf(candidate(10, 0.9, scored(1, "a", 0.9), scored(2, "a2", 0.5)))
        assertThat(DocumentSelection.select(oneDoc, 2, listOf("a2"), emptyMap()).map { it.chunkId.value })
            .containsExactly(2L, 1L)
    }

    private fun leg(role: String, vararg hits: Hit): LegHits =
        LegHits(QueryExpansion.LegRole.ORIGINAL, role, hits.toList())

    private fun candidate(doc: Long, score: Double, vararg chunks: ScoredChunk): DocumentCandidate {
        val remapped = chunks.map { it.copy(hit = it.hit.copy(docId = DocId(doc))) }
        return DocumentCandidate(DocId(doc), "u$doc", score, remapped.maxOfOrNull { it.score } ?: 0.0, remapped)
    }

    private fun scored(id: Long, content: String, score: Double): ScoredChunk =
        ScoredChunk(hit(id, id * 10, content), score)

    private fun hit(id: Long, doc: Long, content: String): Hit =
        Hit(ChunkId(id), DocId(doc), "u$doc", "t", "h", 0, content, 0.0, null, null)
}
