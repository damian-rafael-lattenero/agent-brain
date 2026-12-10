package dev.lattenero.brain

import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.http.responseJson
import dev.lattenero.brain.memory.MemoryRequestException
import dev.lattenero.brain.memory.MemoryService
import dev.lattenero.brain.memory.MemoryStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * `memory recent` is the SessionStart hook's read: the store is its whole
 * dependency. The regression this pins: with the embed provider set to
 * opencode and no key in the environment, the old composition root failed
 * before the query ("embed: opencode API key is not set"), so the hook lost
 * its memory block on every session. The store-only path never acquires a
 * model.
 */
@Tag("integration")
class MemoryReadCliIT {
    private val dim = 768

    private fun config(tag: String): Config =
        TestDatabase.config(tag, provider = "opencode", extra = mapOf("OPENCODE_API_KEY" to ""))

    /** A fresh database with the schema and one memory row. */
    private fun seeded(tag: String, content: String): Config {
        TestEnv.needPostgres()
        val cfg = config(tag)
        Database(cfg).use { db ->
            runBlocking {
                Migrator(db, dim).apply()
                MemoryStore(db).saveRaw(
                    MemoryStore.MemoryRow("preference", content, FloatArray(dim) { 0.5f }),
                    "test-model",
                    "session-1",
                )
            }
        }
        return cfg
    }

    private fun captureStdout(block: () -> Int): Pair<Int, String> {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        return try {
            System.setOut(PrintStream(buffer, true, Charsets.UTF_8))
            block() to buffer.toString(Charsets.UTF_8)
        } finally {
            System.setOut(original)
        }
    }

    @Test
    fun `recent reads the store with no API key and no model graph`() {
        val config = seeded("memread", "the hook reads memory without a key")
        val (exit, out) = captureStdout { runBlocking { memoryRecent(config, listOf("--k", "5")) } }
        assertThat(exit).isEqualTo(EXIT_OK)
        val rows = responseJson.parseToJsonElement(out).jsonArray
        assertThat(rows).hasSize(1)
        val content = rows.single().jsonObject["content"]?.jsonPrimitive?.content
        assertThat(content).isEqualTo("the hook reads memory without a key")
    }

    @Test
    fun `recent keeps the shared limit law`() {
        val config = seeded("memread_bad", "a row")
        val thrown = assertThrows<MemoryRequestException> { runBlocking { memoryRecent(config, listOf("--k", "0")) } }
        assertThat(thrown.message).isEqualTo("limit must be between 1 and ${MemoryService.MAX_K}")
    }
}
