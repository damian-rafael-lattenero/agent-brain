package dev.lattenero.brain.http

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.FakeProvider
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The server's Resource contract on a real loopback socket: acquisition makes
 * /health answer, release stops the engine and frees the port. No sleep is
 * used — the engine's start(wait = false) has bound before it returns, and a
 * second request after release is the observable stop event.
 */
@Tag("integration")
class BrainServerLifecycleIT {
    @Test
    fun `release stops the HTTP engine and frees the port`() = runBlocking<Unit> {
        TestEnv.needPostgres()
        val base = TestDatabase.config("serverlife", provider = "fake")
        val port = ServerSocket(0).use { it.localPort }
        val config = base.copy(httpHost = "127.0.0.1", httpPort = port)
        val db = Database(config)
        val readiness = Readiness(config, db, Migrator(db, config.embedDim), FakeProvider(config.embedDim))
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/health"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build()

        try {
            BrainServer.resource(config, readiness, bus = null, rag = null, indexer = null, memory = null).use {
                val response = client.send(request, HttpResponse.BodyHandlers.ofString())
                assertThat(response.statusCode()).isEqualTo(HttpStatusCode.OK.value)
                assertThat(response.body()).contains("\"status\": \"ok\"")
            }
            // The release is the stop event: the listener is gone.
            assertThatThrownBy { client.send(request, HttpResponse.BodyHandlers.ofString()) }
                .isInstanceOf(java.io.IOException::class.java)
        } finally {
            db.close()
            client.close()
        }
    }
}
