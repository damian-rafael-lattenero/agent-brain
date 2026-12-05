package dev.lattenero.brain.rag

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.FakeProvider
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/** The HyDE leg retrieves a document whose real query vector does not match the question. */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HydeRetrievalIT {
    private val dim = 768
    private val passage = "The deployment orchestrator handoff sequence uses the advisory lock before migration."
    private val provider = FakeProvider(dim, FakeProvider.Mode.BOW)
    private val chat = FakeChatProvider { _, _ -> """{"passage":"$passage"}""" }
    private lateinit var db: Database
    private lateinit var store: RagStore
    private lateinit var targetUri: String

    @BeforeAll
    fun up() = runBlocking<Unit> {
        TestEnv.needPostgres()
        db = Database(TestDatabase.config("hyde_retrieval"))
        Migrator(db, dim).apply()
        store = RagStore(db)
        targetUri = seed(
            "/corpus/runbook.md",
            "runbook.md",
            "# Runbook\nThe orchestrator hands off the deployment.",
            provider.embed(listOf(passage)).single(),
        )
        seed(
            "/corpus/pie.md",
            "pie.md",
            "# Lemon pie\nMix lemons and sugar.",
            provider.embed(listOf("lemon pie recipe with sugar and butter")).single(),
        )
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
    }

    private suspend fun seed(uri: String, title: String, content: String, embedding: FloatArray): String {
        val inserted = store.upsertDocument("test", uri, title, content, Corpus.sha256(content))
        val docId = db.documentId(uri)
        assertThat(inserted).isEqualTo(RagStore.Upsert.Changed(docId, inserted = true))
        store.replaceChunks(docId, provider.model, listOf(RagStore.ChunkRow(0, title, content, embedding)))
        return uri
    }

    @Test
    fun `hyde adds a document-shaped candidate leg and absent by default`() = runBlocking<Unit> {
        val service = RagService(provider, store, chat)
        val without = service.execute(QueryRequest("vague delivery question", k = 5))
        assertThat(without.trace.legs.map { it.role }).doesNotContain(QueryExpansion.LegRole.HYPOTHETICAL)

        val withHyde = service.execute(QueryRequest("vague delivery question", k = 5, hyde = true))
        val leg = withHyde.trace.legs.single { it.role == QueryExpansion.LegRole.HYPOTHETICAL }
        assertThat(leg.text).isEqualTo(passage)
        assertThat(leg.hits.first().uri).isEqualTo(targetUri)
        assertThat(withHyde.response.citations.map { it.uri }).contains(targetUri)
    }
}
