package dev.lattenero.brain.rag

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.ChatProvider
import dev.lattenero.brain.chat.ChatResult
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.FakeProvider
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The read path's chat deadline: the optional chat stages (restatement, HyDE,
 * decomposition, listwise rerank) are best-effort by design, so a provider
 * that never answers must not hold a query. Each stage degrades inside the
 * deadline and the response says so (reranked=false, the fused order stands).
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RerankDeadlineIT {
    private val log = LoggerFactory.getLogger("dev.lattenero.brain.rag.RerankDeadlineIT")
    private val dim = 768
    private val provider = FakeProvider(dim, FakeProvider.Mode.BOW)
    private lateinit var db: Database
    private lateinit var store: RagStore

    /** The 3-arg call (query expansion) answers `{}`; the 4-arg call (rerank) never answers. */
    private class HangingRerankChat : ChatProvider {
        override val name = "fake"
        override val model = "hang-rerank"
        override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult = ChatResult("{}")
        override suspend fun completeJson(system: String, user: String, schema: JsonObject, maxTokens: Int?): ChatResult =
            awaitCancellation()
    }

    /** Answers both calls: `{}` for the expansion, the verdict for the rerank. */
    private class AnsweringChat(private val verdict: String) : ChatProvider {
        override val name = "fake"
        override val model = "answer"
        override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult = ChatResult("{}")
        override suspend fun completeJson(system: String, user: String, schema: JsonObject, maxTokens: Int?): ChatResult =
            ChatResult(verdict)
    }

    /** The 3-arg call (query expansion) never answers; the 4-arg rerank answers. */
    private class HangingExpansionChat(private val verdict: String) : ChatProvider {
        override val name = "fake"
        override val model = "hang-expansion"
        override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult =
            awaitCancellation()
        override suspend fun completeJson(system: String, user: String, schema: JsonObject, maxTokens: Int?): ChatResult =
            ChatResult(verdict)
    }

    @BeforeAll
    fun up() = runBlocking<Unit> {
        TestEnv.needPostgres()
        log.info("rerank deadline: seeding the test store")
        db = Database(TestDatabase.config("rerank_deadline"))
        Migrator(db, dim).apply()
        store = RagStore(db)
        val content = "# Runbook\nThe orchestrator hands off the deployment."
        val uri = "/corpus/runbook.md"
        val embedding = provider.embed(listOf(content)).single()
        store.upsertDocument("test", uri, "runbook.md", content, Corpus.sha256(content))
        val docId = db.documentId(uri)
        store.replaceChunks(
            docId,
            provider.model,
            listOf(RagStore.ChunkRow(0, "runbook.md", content, embedding)),
        )
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `a rerank chat past the deadline degrades to the fused order with reranked=false`() = runBlocking<Unit> {
        val service = RagService(provider, store, HangingRerankChat(), readChatDeadline = 50.milliseconds)
        log.info("rerank deadline: querying with a rerank that never answers")
        val exec = service.execute(QueryRequest("deployment orchestrator handoff", k = 5, rerank = true))
        assertThat(exec.trace.rerankRequested).isTrue
        assertThat(exec.response.reranked).isFalse
        assertThat(exec.response.hits).isNotEmpty
        assertThat(exec.response.hits.first().uri).isEqualTo("/corpus/runbook.md")
    }

    @Test
    fun `a restatement chat past the deadline still returns the fused hits`() = runBlocking<Unit> {
        val service = RagService(
            provider,
            store,
            HangingExpansionChat("""{"order":[1]}"""),
            readChatDeadline = 50.milliseconds,
        )
        log.info("rerank deadline: querying with an expansion that never answers")
        val exec = service.execute(QueryRequest("deployment orchestrator handoff", k = 5, rerank = true))
        assertThat(exec.response.hits).isNotEmpty
        assertThat(exec.response.reranked).isTrue
    }

    @Test
    fun `a chat call inside the deadline rides the listwise order and reports reranked=true`() = runBlocking<Unit> {
        val service = RagService(provider, store, AnsweringChat("""{"order":[1]}"""), readChatDeadline = 2.seconds)
        log.info("rerank deadline: querying with an answering chat")
        val exec = service.execute(QueryRequest("deployment orchestrator handoff", k = 5, rerank = true))
        assertThat(exec.response.reranked).isTrue
        assertThat(exec.response.hits).isNotEmpty
    }
}
