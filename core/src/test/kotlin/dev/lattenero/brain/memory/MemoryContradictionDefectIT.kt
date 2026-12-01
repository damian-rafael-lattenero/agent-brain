package dev.lattenero.brain.memory

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.http.HttpClients
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.EmbeddingProvider
import dev.lattenero.brain.embeddings.OllamaProvider
import io.ktor.client.HttpClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import kotlin.time.Duration.Companion.seconds

/**
 * The high-band contradiction regression, measured with the real local
 * embedder (nomic-embed-text, 2026-11-15):
 *
 * - the NAIVE contradiction "The deploy is pending." vs "The deploy
 *   completed today." measures ~0.81, below the merge threshold;
 * - realistic STATUS-FLIP pairs share nearly all their tokens and land at or
 *   above 0.90: failover in-progress/complete ~0.95, rollout
 *   in-progress/finished ~0.94, migration will-run/ran ~0.94.
 *
 * The old worker merged that band before reconciliation, so the store kept
 * the stale claim as its only truth. The JUDGE path inserts the update
 * provisionally, the durable queue hands both rows to the existing verdict
 * judge, and Supersede invalidates the old claim. This test is the red that
 * the fix turns green; it is not a test of the old defect any more.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemoryContradictionDefectIT {
    private lateinit var config: dev.lattenero.brain.config.Config
    private lateinit var db: Database
    private lateinit var store: MemoryStore
    private lateinit var embedder: EmbeddingProvider
    private var client: HttpClient? = null

    @BeforeAll
    fun up() = runBlocking {
        TestEnv.needPostgres()
        TestEnv.needOllama()
        TestEnv.needOllamaModel(TestEnv.base.ollamaModel)
        config = TestEnv.config(pgUrl = TestDatabase.fresh("contradiction"), provider = "ollama")
        val httpClient = HttpClients.create(config.httpTimeoutS).also { client = it }
        db = Database(config)
        Migrator(db, config.embedDim).apply()
        store = MemoryStore(db)
        embedder = OllamaProvider(httpClient, config.ollamaBaseUrl, config.ollamaModel, config.embedDim, config.embedBatch)
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
        client?.close()
    }

    /** The worker's JUDGE path: two turns, one contradicting statement each. */
    private suspend fun insert(memory: String): MemoryStore.InsertReport {
        val vector = embedder.embed(listOf(memory)).single()
        val transcript = Transcript("e-$memory", "ses-defect", "turn-${memory.hashCode()}", "test", memory, "", emptyList())
        return store.insertAllDeduped(
            transcript,
            embedder.model,
            listOf(MemoryStore.MemoryRow(MemoryKind.FACT.wire, memory, vector)),
            MemoryStore.DuplicatePolicy.JUDGE,
        )
    }

    private fun supersedeJudge(): VerdictJudge {
        val chat = FakeChatProvider { _, _ ->
            FakeChatProvider.json(
                "verdict" to JsonPrimitive("supersede"),
                "rationale" to JsonPrimitive("the newer status flip wins"),
            )
        }
        return VerdictJudge(chat, 10.seconds)
    }

    private suspend fun contents(): List<String> = db.withConnection { conn ->
        conn.createStatement().use { st ->
            st.executeQuery("SELECT content FROM memories ORDER BY id").use { rs ->
                generateSequence { if (rs.next()) rs.getString(1) else null }.toList()
            }
        }
    }

    @Test
    fun `the naive contradiction measures below the merge band - the defect is band-dependent`() = runBlocking<Unit> {
        val naive = listOf("The deploy is pending.", "The deploy completed today.")
        val vectors = embedder.embed(naive)
        val cosine = MemoryDedup.cosine(vectors[0], vectors[1])
        // Pinned measurement (nomic-embed-text, 2026-11-15): ~0.8095. The pair
        // is genuinely contradicting yet sits in the merely-related band, so
        // dedup cannot see it either — below the band, contradiction is free.
        assertThat(cosine)
            .withFailMessage("naive pair measured $cosine; the pinned model behavior changed — re-measure")
            .isLessThan(MemoryDedup.SIMILARITY)
    }

    @Test
    fun `a realistic status-flip contradiction lands in the merge band`() = runBlocking<Unit> {
        val pairs = listOf(
            "The orders database failover is in progress." to "The orders database failover is complete.",
            "The rollout of the new search index is in progress." to "The rollout of the new search index is finished.",
            "The migration will run on Saturday." to "The migration ran on Saturday.",
        )
        val vectors = embedder.embed(pairs.flatMap { listOf(it.first, it.second) })
        for ((index, pair) in pairs.withIndex()) {
            val cosine = MemoryDedup.cosine(vectors[2 * index], vectors[2 * index + 1])
            assertThat(cosine)
                .withFailMessage("status-flip pair '$pair' measured $cosine — the pinned failure mode moved")
                .isGreaterThanOrEqualTo(MemoryDedup.SIMILARITY)
        }
    }

    @Test
    fun `the contradiction reaches the verdict judge and the update wins`() = runBlocking<Unit> {
        val stale = "The orders database failover is in progress."
        val fresh = "The orders database failover is complete."
        val vectors = embedder.embed(listOf(stale, fresh))
        val measured = MemoryDedup.cosine(vectors[0], vectors[1])
        assertThat(measured)
            .withFailMessage("pinned pair measured $measured — the pinned failure mode moved")
            .isGreaterThanOrEqualTo(MemoryDedup.SIMILARITY)

        val first = insert(stale)
        assertThat(first.inserted).isEqualTo(1)
        assertThat(first.merged).isEmpty()

        // The contradicting update is NOT absorbed: it lands provisionally so
        // the durable queue can put both claims in front of the judge.
        val second = insert(fresh)
        assertThat(second.inserted).isEqualTo(1)
        assertThat(second.merged).isEmpty()
        assertThat(contents()).containsExactly(stale, fresh)

        val report = MemoryReconciler(store, supersedeJudge())
            .reconcilePending(embedder.model, halfLifeDays = 30)
        assertThat(report.invalidated).isEqualTo(1)
        assertThat(report.skipped).isZero()

        assertThat(store.isInvalidated(first.insertedIds.single())).isTrue()
        assertThat(store.isInvalidated(second.insertedIds.single())).isFalse()

        // Invalidation preserves the stale row as evidence, but retrieval
        // surfaces only the new claim.
        val queryVector = embedder.embed(listOf("did the orders database failover complete?")).single()
        val hits = store.search(queryVector, "failover complete", embedder.model, k = 5, lifecycle = Lifecycle.Params(30))
        assertThat(hits.map { it.content }).containsExactly(fresh)
    }
}
