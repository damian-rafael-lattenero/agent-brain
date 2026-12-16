package dev.lattenero.brain.http

import dev.lattenero.brain.Brain
import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.embeddings.BaseProvider
import dev.lattenero.brain.embeddings.FakeProvider
import dev.lattenero.brain.embeddings.ProviderUnavailable
import dev.lattenero.brain.rag.AnswerOutcome
import dev.lattenero.brain.rag.AnswerResponse
import dev.lattenero.brain.rag.AnswerService
import dev.lattenero.brain.rag.Chunker
import dev.lattenero.brain.rag.Citation
import dev.lattenero.brain.rag.Corpus
import dev.lattenero.brain.rag.QueryResponse
import dev.lattenero.brain.rag.RagQueryLogger
import dev.lattenero.brain.rag.RagStats
import dev.lattenero.brain.rag.RagStore
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory

private const val LOGGER_NAME = "agent-brain.ragquery.test"
private val log = LoggerFactory.getLogger(LOGGER_NAME)

@Tag("e2e")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RagQueryTest {
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var config: Config

    @BeforeAll
    fun up() {
        TestEnv.needPostgres()
        config = TestDatabase.config("ragquery")
        runBlocking {
            Brain.resource(config, FakeProvider(config.embedDim, FakeProvider.Mode.BOW)).use { brain ->
                brain.migrator.apply()
                val docs = mapOf(
                    "/c/redpanda.md" to "Redpanda\nRedpanda is a Kafka-compatible broker; the bridge produces keyed by session id.",
                    "/c/hnsw.md" to "HNSW\nAn HNSW index answers cosine nearest-neighbour queries over pgvector columns.",
                )
                for ((uri, text) in docs) {
                    val inserted = brain.ragStore.upsertDocument(
                        "t", uri, uri.substringAfterLast('/'), text, Corpus.sha256(text),
                    )
                    val id = documentId(brain.db, uri)
                    assertThat(inserted).isEqualTo(RagStore.Upsert.Changed(id, inserted = true))
                    val chunks = Chunker().chunk(uri.substringAfterLast('/'), text)
                    val vectors = brain.provider.embed(chunks.map { it.content })
                    brain.ragStore.replaceChunks(id, brain.provider.model, chunks.zip(vectors) { c, v -> RagStore.ChunkRow(c.ordinal, c.heading, c.content, v) })
                }
            }
        }
    }

    private fun provider() = FakeProvider(config.embedDim, FakeProvider.Mode.BOW)

    private suspend fun documentId(db: Database, uri: String): Long = db.withConnection { conn ->
        conn.prepareStatement("SELECT id FROM documents WHERE uri = ?").use { ps ->
            ps.setString(1, uri)
            ps.executeQuery().use { rs ->
                require(rs.next()) { "document $uri was not inserted" }
                rs.getLong(1)
            }
        }
    }

    @Test
    fun `a query returns ranked hits with citations`() = testApplication {
        Brain.resource(config, provider()).use { brain ->
            application { brainModule(brain.config, brain.readiness, brain.bus, brain.rag) }
            val response = client.post("/rag/query") {
                contentType(ContentType.Application.Json)
                setBody("""{"query": "kafka compatible broker keyed by session", "k": 2}""")
            }
            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.decodeFromString<QueryResponse>(response.bodyAsText())
            assertThat(body.embedModel).isEqualTo("fake-bow")
            assertThat(body.hits).hasSize(2)
            assertThat(body.hits.first().uri).isEqualTo("/c/redpanda.md")
            assertThat(body.citations.first().title).isEqualTo("redpanda.md")
            assertThat(body.citations.first().heading).isEqualTo("redpanda.md")
            assertThat(body.citations.first().score).isGreaterThan(0.0)
        }
    }

    @Test
    fun `bad requests are 400 with a reason`() = testApplication {
        Brain.resource(config, provider()).use { brain ->
            application { brainModule(brain.config, brain.readiness, brain.bus, brain.rag) }
            val empty = client.post("/rag/query") {
                contentType(ContentType.Application.Json)
                setBody("""{"query": "   "}""")
            }
            assertThat(empty.status).isEqualTo(HttpStatusCode.BadRequest)
            assertThat(empty.bodyAsText()).contains("must not be empty")
            val tooMany = client.post("/rag/query") {
                contentType(ContentType.Application.Json)
                setBody("""{"query": "x", "k": 500}""")
            }
            assertThat(tooMany.status).isEqualTo(HttpStatusCode.BadRequest)
            val garbage = client.post("/rag/query") {
                contentType(ContentType.Application.Json)
                setBody("""{"nope": 1}""")
            }
            assertThat(garbage.status).isEqualTo(HttpStatusCode.BadRequest)
        }
    }

    @Test
    fun `a provider outage on query answers 503 service unavailable`() = testApplication {
        val broken = object : BaseProvider() {
            override val name = "broken"
            override val model = "broken-model"
            override val dim = config.embedDim

            override suspend fun embedAll(texts: List<String>): List<FloatArray> =
                throw ProviderUnavailable("provider down")
        }
        Brain.resource(config, broken).use { brain ->
            application { brainModule(brain.config, brain.readiness, brain.bus, brain.rag) }
            log.info("provider outage probe: posting query")
            val response = client.post("/rag/query") {
                contentType(ContentType.Application.Json)
                setBody("""{"query": "kafka compatible broker keyed by session", "k": 1}""")
            }
            assertThat(response.status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            assertThat(response.bodyAsText()).contains("provider down")
        }
    }

    @Test
    fun `an answer carries its concept and valid citations and logs its evidence`() = testApplication {
        val chat = FakeChatProvider { _, _ ->
            """{"answer":"Redpanda is the Kafka-compatible broker.","citations":[1]}"""
        }
        Brain.resource(config, provider(), chat).use { brain ->
            application {
                brainModule(
                    brain.config, brain.readiness, brain.bus, brain.rag,
                    ragQueryLogger = brain.ragQueryLog, answer = brain.answer,
                )
            }
            val query = "kafka compatible broker keyed by session"
            val response = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"$query","k":1}""")
            }

            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.decodeFromString<AnswerResponse>(response.bodyAsText())
            val expectedCitations = body.hits.map { Citation(it.uri, it.title, it.heading, it.ordinal, it.score) }
            assertThat(body.outcome)
                .isEqualTo(AnswerOutcome.Grounded("Redpanda is the Kafka-compatible broker.", expectedCitations))
            assertThat(expectedCitations.map { it.uri }).containsExactly("/c/redpanda.md")
            assertThat(body.chatModel).isEqualTo("fake-chat")
            val logged = answerLog(brain, query)
            assertThat(logged.status).isEqualTo("grounded")
            assertThat(logged.answer).contains("Redpanda")
            assertThat(logged.citations).contains("/c/redpanda.md")
            assertThat(logged.chunkIds).isNotEqualTo("[]")
            assertThat(logged.embedModel).isEqualTo("fake-bow")
            assertThat(logged.chatModel).isEqualTo("fake-chat")
            assertThat(logged.failure).isNull()
            assertThat(logged.graded).isFalse()
        }
    }

    @Test
    fun `an answer abstains and validates the request`() = testApplication {
        val chat = FakeChatProvider { _, _ -> """{"answer":"unknown","citations":[]}""" }
        Brain.resource(config, provider(), chat).use { brain ->
            application { brainModule(brain.config, brain.readiness, brain.bus, brain.rag, answer = brain.answer) }
            val response = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"kafka compatible broker keyed by session","k":1}""")
            }
            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.decodeFromString<AnswerResponse>(response.bodyAsText())
            assertThat(body.outcome).isEqualTo(AnswerOutcome.InsufficientEvidence())

            val empty = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"   "}""")
            }
            assertThat(empty.status).isEqualTo(HttpStatusCode.BadRequest)
            val tooMany = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"kafka","k":500}""")
            }
            assertThat(tooMany.status).isEqualTo(HttpStatusCode.BadRequest)
        }
    }

    @Test
    fun `a zero-hit answer is served and logged as insufficient evidence`() = testApplication {
        val chat = FakeChatProvider { _, _ -> error("empty retrieval must not call the answer model") }
        val answer = AnswerService(
            retrieve = { request ->
                QueryResponse(
                    query = request.query,
                    embedModel = "fake-bow",
                    hits = emptyList(),
                    citations = emptyList(),
                    relevant = false,
                )
            },
            chat = chat,
        )
        Brain.resource(config, provider(), chat).use { brain ->
            application {
                brainModule(
                    brain.config, brain.readiness, brain.bus, brain.rag,
                    ragQueryLogger = brain.ragQueryLog, answer = answer,
                )
            }
            val query = "an answer with no indexed evidence"
            val response = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"$query","k":1}""")
            }

            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.decodeFromString<AnswerResponse>(response.bodyAsText())
            assertThat(body.outcome).isEqualTo(AnswerOutcome.InsufficientEvidence())
            assertThat(chat.calls).isEmpty()
            val logged = answerLog(brain, query)
            assertThat(logged.status).isEqualTo("insufficient_evidence")
            assertThat(logged.chunkIds).isEqualTo("[]")
            assertThat(logged.answer).contains("don't know")
            assertThat(logged.graded).isFalse()
        }
    }

    @Test
    fun `a telemetry failure never breaks the answer`() = testApplication {
        val chat = FakeChatProvider { _, _ ->
            """{"answer":"Redpanda is the Kafka-compatible broker.","citations":[1]}"""
        }
        val broken = Database(TestDatabase.config("ragquery"))
        broken.close()
        Brain.resource(config, provider(), chat).use { brain ->
            application {
                brainModule(
                    brain.config, brain.readiness, brain.bus, brain.rag,
                    ragQueryLogger = RagQueryLogger(broken), answer = brain.answer,
                )
            }
            val response = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"kafka compatible broker keyed by session","k":1}""")
            }

            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.decodeFromString<AnswerResponse>(response.bodyAsText())
            val expectedCitations = body.hits.map { Citation(it.uri, it.title, it.heading, it.ordinal, it.score) }
            assertThat(body.outcome)
                .isEqualTo(AnswerOutcome.Grounded("Redpanda is the Kafka-compatible broker.", expectedCitations))
        }
    }

    @Test
    fun `malformed model output is a logged bad gateway, not missing evidence`() = testApplication {
        val chat = FakeChatProvider { _, _ -> "not JSON" }
        Brain.resource(config, provider(), chat).use { brain ->
            application {
                brainModule(
                    brain.config, brain.readiness, brain.bus, brain.rag,
                    ragQueryLogger = brain.ragQueryLog, answer = brain.answer,
                )
            }
            val query = "kafka compatible broker keyed by session"
            val response = client.post("/rag/answer") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"$query","k":1}""")
            }

            assertThat(response.status).isEqualTo(HttpStatusCode.BadGateway)
            assertThat(response.bodyAsText()).contains("did not return JSON")
            val logged = answerLog(brain, query)
            assertThat(logged.status).isEqualTo("invalid_model_output")
            assertThat(logged.chunkIds).isNotEqualTo("[]")
            assertThat(logged.answer).isNull()
            assertThat(logged.failure).contains("did not return JSON")
            assertThat(logged.graded).isFalse()
        }
    }

    @Test
    fun `stats report the indexed corpus`() = testApplication {
        Brain.resource(config, provider()).use { brain ->
            application { brainModule(brain.config, brain.readiness, brain.bus, brain.rag) }
            val stats = json.decodeFromString<RagStats>(client.get("/rag/stats").bodyAsText())
            assertThat(stats.documents).isEqualTo(2)
            assertThat(stats.chunks).isGreaterThan(0)
            assertThat(stats.bySource).containsEntry("t", 2L)
        }
    }

    private data class AnswerLogRow(
        val chunkIds: String,
        val status: String,
        val answer: String?,
        val citations: String,
        val embedModel: String,
        val chatModel: String,
        val failure: String?,
        val graded: Boolean,
    )

    private suspend fun answerLog(brain: Brain, query: String): AnswerLogRow = brain.db.withConnection { conn ->
        val sql = """
            SELECT chunk_ids, answer_status, answer_text, answer_citations,
              embed_model, chat_model, answer_failure, graded
            FROM rag_query_log WHERE query = ? ORDER BY id DESC LIMIT 1
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, query)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "the answer was served but its evidence was not logged" }
                AnswerLogRow(
                    chunkIds = rs.getString("chunk_ids"),
                    status = rs.getString("answer_status"),
                    answer = rs.getString("answer_text"),
                    citations = rs.getString("answer_citations"),
                    embedModel = rs.getString("embed_model"),
                    chatModel = rs.getString("chat_model"),
                    failure = rs.getString("answer_failure"),
                    graded = rs.getBoolean("graded"),
                )
            }
        }
    }
}
