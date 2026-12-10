package dev.lattenero.brain.rag

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.FakeProvider
import kap.CircuitBreaker
import kap.MaxFailures
import kap.RetryAfter
import kap.evalGraph
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Context enters both retrieval legs, is persisted, and is reused by a forced reindex. */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContextualIndexIT {
    private val dim = 768
    private lateinit var db: Database
    private lateinit var store: RagStore
    private lateinit var root: Path
    private val provider = FakeProvider(dim, FakeProvider.Mode.BOW)
    private val chat = FakeChatProvider { _, user ->
        if ("advisory lock" in user) {
            """{"context":"This runbook explains the handoff sequence for the deployment orchestrator."}"""
        } else {
            """{"context":"This file explains the lemon pie recipe and its oven timing."}"""
        }
    }
    private val contextModel = "${chat.model}+${ChunkContextualizer.PROMPT_REVISION}"

    @BeforeAll
    fun up() = runBlocking<Unit> {
        TestEnv.needPostgres()
        db = Database(TestDatabase.config("contextual_index"))
        Migrator(db, dim).apply()
        store = RagStore(db)
        root = Files.createTempDirectory("agent-brain-context")
        Files.writeString(root.resolve("runbook.md"), "# Deploy\nThe advisory lock serializes migration runners.")
        Files.writeString(root.resolve("pie.md"), "# Lemon pie\nMix lemons, sugar and butter.")
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `generated context is retrievable and a forced reindex reuses it`() = runBlocking<Unit> {
        val first = indexer().indexGlobs(listOf("$root/*.md"))
        assertThat(first.contextsGenerated).isEqualTo(2)
        assertThat(first.contextFallbacks).isZero
        assertThat(first.contextModel).isEqualTo(contextModel)
        val callsAfterFirst = chat.calls.size

        val uri = root.resolve("runbook.md").toString()
        val target = store.upsertDocument(
            "test",
            uri,
            "runbook.md",
            Files.readString(root.resolve("runbook.md")),
            Corpus.sha256(Files.readString(root.resolve("runbook.md"))),
        )
        val docId = db.documentId(uri)
        assertThat(target).isEqualTo(RagStore.Upsert.Unchanged(docId))
        val context = store.documentContext(docId, contextModel)
        assertThat(context?.text).contains("handoff sequence")
        assertThat(context?.origin).isEqualTo(ContextOrigin.GENERATED)

        val query = "handoff sequence deployment orchestrator"
        val chunks = store.search(provider.embed(listOf(query)).single(), query, provider.model, 5)
        assertThat(chunks.first().uri).isEqualTo(root.resolve("runbook.md").toString())

        val response = RagService(provider, store).query(QueryRequest(query, k = 5))
        assertThat(response.citations.map { it.uri }).contains(root.resolve("runbook.md").toString())

        val fts = store.search(provider.embed(listOf("lemon oven")).single(), "handoff sequence", provider.model, 5)
        assertThat(fts.first { it.uri == root.resolve("runbook.md").toString() }.textRank).isEqualTo(1)

        val forced = indexer().indexGlobs(listOf("$root/*.md"), force = true)
        assertThat(forced.contextsReused).isEqualTo(2)
        assertThat(forced.contextsGenerated).isZero
        assertThat(chat.calls.size).isEqualTo(callsAfterFirst)
    }

    private fun indexer(): Indexer {
        val tracer = CountingTracer()
        val pipeline = EmbedPipeline(
            provider,
            batchSize = 4,
            concurrency = 2,
            timeout = 30.seconds,
            tracer = tracer,
            breaker = CircuitBreaker(maxFailures = MaxFailures(100), retryAfter = RetryAfter(1.minutes)),
        )
        val contextualizer = ChunkContextualizer(
            chat = chat,
            timeout = 5.seconds,
            tracer = tracer,
            breaker = CircuitBreaker(maxFailures = MaxFailures(100), retryAfter = RetryAfter(1.minutes)),
            attempts = 1,
        )
        return Indexer(
            store,
            pipeline,
            tracer,
            IndexerOptions(docConcurrency = 2, contextualizer = contextualizer),
        )
    }
}
