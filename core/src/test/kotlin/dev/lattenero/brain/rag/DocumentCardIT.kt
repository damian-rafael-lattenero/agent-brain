package dev.lattenero.brain.rag

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import kotlin.math.sqrt

/** A document card can propose evidence that neither chunk leg proposed. */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DocumentCardIT {
    private val dim = 768
    private lateinit var db: Database
    private lateinit var store: RagStore

    @BeforeAll
    fun up() = runBlocking {
        TestEnv.needPostgres()
        db = Database(TestDatabase.config("document_card"))
        Migrator(db, dim).apply()
        store = RagStore(db)
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `a matching card returns the nearest evidence chunk with its document rank`() = runBlocking<Unit> {
        val content = "A document whose chunks use unrelated vocabulary."
        val inserted = store.upsertDocument(
            "test",
            "/corpus/card.md",
            "card.md",
            content,
            Corpus.sha256(content),
        )
        val docId = db.documentId("/corpus/card.md")
        assertThat(inserted).isEqualTo(RagStore.Upsert.Changed(docId, inserted = true))
        val query = basis(0)
        val nearest = basis(0)
        nearest[1] = 1.0f
        store.replaceChunks(
            docId,
            MODEL,
            listOf(
                RagStore.ChunkRow(0, "card.md > Far", "unrelated far chunk", basis(2)),
                RagStore.ChunkRow(1, "card.md > Near", "nearest available evidence", nearest),
            ),
            RagStore.DocumentCardRow("the query concept described at document level", query),
        )

        val hits = store.searchDocumentCards(query, MODEL, k = 5)

        assertThat(hits).hasSize(1)
        val hit = hits.single()
        assertThat(hit.docId).isEqualTo(DocId(docId))
        assertThat(hit.uri).isEqualTo("/corpus/card.md")
        assertThat(hit.content).isEqualTo("nearest available evidence")
        assertThat(hit.score).isEqualTo(Rrf.contribution(1))
        assertThat(hit.vectorRank).isNull()
        assertThat(hit.textRank).isNull()
        assertThat(hit.similarity).isCloseTo(1.0 / sqrt(2.0), within(0.0001))
        assertThat(store.searchDocumentCards(query, "another-model", k = 5)).isEmpty()
    }

    @Test
    fun `candidate search fuses only the top document card`() = runBlocking<Unit> {
        val content = "A second document that must not contribute more than one card vote."
        val inserted = store.upsertDocument(
            "test",
            "/corpus/second-card.md",
            "second-card.md",
            content,
            Corpus.sha256(content),
        )
        val docId = db.documentId("/corpus/second-card.md")
        assertThat(inserted).isEqualTo(RagStore.Upsert.Changed(docId, inserted = true))
        store.replaceChunks(
            docId,
            MODEL,
            listOf(RagStore.ChunkRow(0, "second-card.md", content, basis(6))),
            RagStore.DocumentCardRow("a distinct second card", basis(5)),
        )

        val candidates = store.searchCandidates(basis(5), "ignored text", MODEL, k = 5)

        assertThat(candidates.documents).hasSize(RagStore.DOCUMENT_LEG_DEPTH)
        assertThat(candidates.documents.single().uri).isEqualTo("/corpus/second-card.md")
    }

    private fun basis(index: Int): FloatArray = FloatArray(dim).also { it[index] = 1.0f }

    companion object {
        private const val MODEL = "test-model"
    }
}
