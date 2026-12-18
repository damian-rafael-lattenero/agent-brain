package dev.lattenero.brain.http

import dev.lattenero.brain.Brain
import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.VERSION
import dev.lattenero.brain.embeddings.BaseProvider
import dev.lattenero.brain.embeddings.EmbedReadMetrics
import dev.lattenero.brain.embeddings.FakeProvider
import dev.lattenero.brain.embeddings.ProviderUnavailable
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory

private const val LOGGER_NAME = "agent-brain.serverready.test"
private const val HEALTH_PROBE_LOG = "health probe: requesting /health"

private val log = LoggerFactory.getLogger(LOGGER_NAME)

/** Real database, real routes, in-process server; only the embedding model is fake. */
@Tag("e2e")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServerReadyTest {
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var sharedConfig: dev.lattenero.brain.config.Config

    @BeforeAll
    fun up() {
        TestEnv.needPostgres()
        sharedConfig = TestDatabase.config("server")
    }

    @Test
    fun `health answers with the version and a redacted config`() = testApplication {
        // a FAKE secret: this test proves /health never leaks it
        val secret = "s3cret-that-must-never-leak" // gitleaks:allow — fixture, not a credential
        Brain.resource(sharedConfig.copy(pgPassword = secret, glmApiKey = "sk-$secret"), FakeProvider(768)).use { brain ->
            application { brainModule(brain.config, brain.readiness) }
            val response = client.get("/health")
            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertThat(body["version"]!!.jsonPrimitive.content).isEqualTo(VERSION)
            assertThat(body["config"]!!.jsonObject["pg_password_set"]!!.jsonPrimitive.content).isEqualTo("true")
            assertThat(body["config"]!!.jsonObject["glm"]!!.jsonObject["key_set"]!!.jsonPrimitive.content).isEqualTo("true")
            assertThat(response.bodyAsText()).doesNotContain(secret)
        }
    }

    @Test
    fun `health exposes the read-path embed stats when wired`() = testApplication {
        val stats = EmbedReadMetrics(calls = 3, failures = 1, timeouts = 1, p50Ms = 1_200, p95Ms = 9_000)
        Brain.resource(sharedConfig, FakeProvider(768)).use { brain ->
            application { brainModule(brain.config, brain.readiness, embedReadStats = { stats }) }
            log.info(HEALTH_PROBE_LOG)
            val response = client.get("/health")
            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val body = json.parseToJsonElement(response.bodyAsText()).jsonObject
            val embedRead = requireNotNull(body["embedRead"]).jsonObject
            val calls = requireNotNull(embedRead["calls"]).jsonPrimitive.content
            val timeouts = requireNotNull(embedRead["timeouts"]).jsonPrimitive.content
            val p95 = requireNotNull(embedRead["p95Ms"]).jsonPrimitive.content
            assertThat(calls).isEqualTo("3")
            assertThat(timeouts).isEqualTo("1")
            assertThat(p95).isEqualTo("9000")
        }
    }

    @Test
    fun `ready is green once migrations are applied and the provider embeds`() = testApplication {
        Brain.resource(sharedConfig, FakeProvider(768)).use { brain ->
            brain.migrator.apply()
            application { brainModule(brain.config, brain.readiness) }
            val response = client.get("/ready")
            assertThat(response.status).isEqualTo(HttpStatusCode.OK)
            val report = json.decodeFromString<ReadyResponse>(response.bodyAsText())
            assertThat(report.ok).isTrue
            assertThat(report.checks.db.applied).isGreaterThanOrEqualTo(1)
            assertThat(report.checks.db.pending).isEmpty()
            assertThat(report.checks.db.embedDim).isEqualTo(768)
            assertThat(report.checks.embed.provider).isEqualTo("fake")
            assertThat(report.checks.embed.ok).isTrue
        }
    }

    @Test
    fun `ready is 503 degraded when the provider is down, with the reason`() = testApplication {
        val down = object : BaseProvider() {
            override val name = "fake"
            override val model = "down"
            override val dim = 768
            override suspend fun embedAll(texts: List<String>): List<FloatArray> = throw ProviderUnavailable("model server offline")
        }
        Brain.resource(sharedConfig, down).use { brain ->
            brain.migrator.apply()
            application { brainModule(brain.config, brain.readiness) }
            val response = client.get("/ready")
            assertThat(response.status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            val report = json.decodeFromString<ReadyResponse>(response.bodyAsText())
            assertThat(report.status).isEqualTo(ReadyResponse.STATUS_DEGRADED)
            assertThat(report.checks.db.ok).isTrue
            assertThat(report.checks.embed.ok).isFalse
            assertThat(report.checks.embed.detail).contains("model server offline")
        }
    }

    @Test
    fun `ready is 503 when the database is unreachable, and says so`() = testApplication {
        val config = sharedConfig.copy(pgUrl = "jdbc:postgresql://127.0.0.1:1/nowhere?connectTimeout=1&loginTimeout=1")
        Brain.resource(config, FakeProvider(768)).use { brain ->
            application { brainModule(brain.config, brain.readiness) }
            val response = client.get("/ready")
            assertThat(response.status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            val report = json.decodeFromString<ReadyResponse>(response.bodyAsText())
            assertThat(report.checks.db.ok).isFalse
            assertThat(report.checks.db.detail).isNotBlank
            assertThat(report.checks.embed.ok).isTrue
        }
    }
}
