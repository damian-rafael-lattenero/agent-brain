package dev.lattenero.brain.memory

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.EmbeddingProvider
import dev.lattenero.brain.embeddings.ProviderHealth
import dev.lattenero.brain.rag.CountingTracer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * `/memory save` is the manual write path. It must obey the same truth rule
 * as the worker: a high-similarity correction is a verdict candidate, never
 * an insert-time merge into the stale row.
 */
@Tag("integration")
class MemorySaveIT {
    private val dim = 768
    private val oldClaim = "The orders database failover is in progress."
    private val newClaim = "The orders database failover completed today."

    private class Fixture(val db: Database, val store: MemoryStore) : AutoCloseable {
        override fun close() = db.close()
    }

    private fun fixture(tag: String): Fixture {
        TestEnv.needPostgres()
        val config = TestDatabase.config(tag, provider = "fake")
        val db = Database(config)
        runBlocking { Migrator(db, dim).apply() }
        return Fixture(db, MemoryStore(db))
    }

    /** Pinned vectors: the contradiction pair sits at cosine 0.95. */
    private val provider = object : EmbeddingProvider {
        override val name = "test"
        override val model = "test-model"
        override val dim = this@MemorySaveIT.dim

        override suspend fun embed(texts: List<String>): List<FloatArray> = texts.map { text ->
            when {
                text.contains("completed") -> TestVectors.at(0.95, axis = 0)
                text.contains("in progress") -> TestVectors.at(1.0, axis = 0)
                else -> TestVectors.at(1.0, axis = 1)
            }
        }

        override suspend fun health(): ProviderHealth = ProviderHealth(name, model, dim, ok = true, detail = "test")
    }

    private fun judge(verdict: String): VerdictJudge {
        val chat = FakeChatProvider { _, _ ->
            FakeChatProvider.json(
                "verdict" to JsonPrimitive(verdict),
                "rationale" to JsonPrimitive("scripted manual-save verdict"),
            )
        }
        return VerdictJudge(chat, 10.seconds)
    }

    private fun service(f: Fixture, judge: VerdictJudge): MemoryService {
        val extractor = MemoryExtractor(
            FakeChatProvider { _, _ -> "{}" },
            10.seconds,
            CountingTracer(),
        )
        return MemoryService(
            provider,
            f.store,
            extractor,
            halfLifeDays = 30,
            reconciler = MemoryReconciler(f.store, judge),
        )
    }

    @Test
    fun `a manual Supersede invalidates the old claim and returns the new one`() = runBlocking<Unit> {
        fixture("save_supersede").use { f ->
            val service = service(f, judge("supersede"))
            val old = service.save(MemorySaveRequest(MemoryKind.FACT, oldClaim))
            val fresh = service.save(MemorySaveRequest(MemoryKind.FACT, newClaim))

            assertThat(fresh.id).isNotEqualTo(old.id)
            assertThat(f.store.isInvalidated(old.id)).isTrue()
            assertThat(f.store.isInvalidated(fresh.id)).isFalse()

            val hits = f.store.search(
                provider.embed(listOf("failover complete")).single(),
                "failover complete",
                provider.model,
                k = 5,
                lifecycle = Lifecycle.Params(30),
            )
            assertThat(hits.map { it.content }).contains(fresh.content).doesNotContain(old.content)
        }
    }

    @Test
    fun `a manual Same returns the reinforced old row and absorbs the new one`() = runBlocking<Unit> {
        fixture("save_same").use { f ->
            val service = service(f, judge("same"))
            val old = service.save(MemorySaveRequest(MemoryKind.FACT, oldClaim))
            val fresh = service.save(MemorySaveRequest(MemoryKind.FACT, newClaim))

            assertThat(fresh.id).isEqualTo(old.id)
            assertThat(f.store.byId(fresh.id)?.salience).isGreaterThan(1.0)
            assertThat(f.store.byId(old.id)).isNotNull()
        }
    }

    @Test
    fun `a manual save during a chat outage stays pending, never silently merges`() = runBlocking<Unit> {
        fixture("save_outage").use { f ->
            val down = VerdictJudge(FakeChatProvider { _, _ -> throw IllegalStateException("ollama is down") }, 10.seconds)
            val service = service(f, down)
            val old = service.save(MemorySaveRequest(MemoryKind.FACT, oldClaim))
            val fresh = service.save(MemorySaveRequest(MemoryKind.FACT, newClaim))

            assertThat(f.store.isInvalidated(old.id)).isFalse()
            assertThat(f.store.isInvalidated(fresh.id)).isFalse()
            assertThat(f.store.pendingReconciliations(limit = 10, maxAttempts = 5)).contains(fresh.id)
        }
    }
}
