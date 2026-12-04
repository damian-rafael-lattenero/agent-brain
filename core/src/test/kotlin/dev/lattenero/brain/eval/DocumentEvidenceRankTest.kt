package dev.lattenero.brain.eval

import dev.lattenero.brain.rag.ChunkId
import dev.lattenero.brain.rag.DocId
import dev.lattenero.brain.rag.Hit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Document evidence is a whole-document fact: needles may live in different chunks. */
class DocumentEvidenceRankTest {

    @Test
    fun `needles split across chunks of one document are supported at its first hit`() {
        val hits = listOf(
            hit(1, doc = 10, "alpha chunk"),
            hit(2, doc = 20, "12:33 storm is here"),
            hit(3, doc = 20, "the list index was wrong"),
        )
        val documents = mapOf(20L to "12:33 storm is here; the list index was wrong")
        assertThat(documentEvidenceRank(hits, listOf("12:33 storm", "list index"), documents)).isEqualTo(2)
    }

    @Test
    fun `one missing needle, an unfetched document or no needles gives no evidence`() {
        val hits = listOf(hit(1, doc = 20, "12:33 storm"))
        assertThat(documentEvidenceRank(hits, listOf("12:33 storm", "list index"), mapOf(20L to "12:33 storm")))
            .isNull()
        assertThat(documentEvidenceRank(hits, listOf("12:33 storm"), emptyMap())).isNull()
        assertThat(documentEvidenceRank(hits, emptyList(), mapOf(20L to "12:33 storm"))).isNull()
    }

    private fun hit(id: Long, doc: Long, content: String): Hit =
        Hit(ChunkId(id), DocId(doc), "u$doc", "t", "h", 0, content, 0.0, null, null)
}
