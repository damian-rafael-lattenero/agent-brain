// lang-ok: quoted record — "ñandú" is the non-ASCII round-trip fixture.
package dev.lattenero.brain.bus

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import kap.evalGraph
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PgBusIngestIT {
    private lateinit var config: Config
    private lateinit var db: Database
    private val json = Json { ignoreUnknownKeys = true }

    @BeforeAll
    fun up() {
        TestEnv.needPostgres()
        config = TestDatabase.config("bus")
        db = Database(config)
        runBlocking { Migrator(db, config.embedDim).apply() }
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
    }

    private fun fixtureLines(): List<String> {
        val stream = requireNotNull(ClassLoader.getSystemResourceAsStream("bus/sample-bot-publisher.jsonl")) {
            "missing bus fixture"
        }
        return stream.bufferedReader().use { it.readLines() }.filter { it.isNotBlank() }
    }

    private fun fixtureEvents(): List<BusEvent> =
        fixtureLines().map { json.decodeFromString<BusEvent>(it) }

    @Test
    fun `a batch is inserted once and a repeat of it is counted as duplicates`() = runBlocking<Unit> {
        val ingest = PgBusIngest.of(db).evalGraph()
        val events = fixtureEvents().map { it.copy(id = "batch-" + it.id) }
        ingest.handle(events)
        assertThat(ingest.stats.snapshot().inserted).isEqualTo(events.size.toLong())
        ingest.handle(events)
        val counters = ingest.stats.snapshot()
        assertThat(counters.seen).isEqualTo(events.size * 2L)
        assertThat(counters.inserted).isEqualTo(events.size.toLong())
        assertThat(counters.duplicates).isEqualTo(events.size.toLong())
        assertThat(counters.lastKind).isEqualTo("turn.failed")
    }

    @Test
    fun `payloads land as jsonb and timestamps as timestamptz`() = runBlocking<Unit> {
        val ingest = PgBusIngest.of(db).evalGraph()
        val started = fixtureEvents().first { it.kind == BusKind.TURN_STARTED }.copy(id = "jsonb-probe")
        ingest.handle(listOf(started))
        val (title, prompt, year) = db.withConnection { conn ->
            conn.prepareStatement("SELECT payload->>'title', payload->>'prompt', extract(year from ts)::int FROM bus_events WHERE id = ?").use { ps ->
                ps.setString(1, "jsonb-probe")
                ps.executeQuery().use { rs -> rs.next(); Triple(rs.getString(1), rs.getString(2), rs.getInt(3)) }
            }
        }
        assertThat(title).isEqualTo("CV")
        assertThat(prompt).contains("ñandú")
        assertThat(year).isEqualTo(2026)
    }

    @Test
    fun `golden - replaying the whole bus twice leaves the database identical`() = runBlocking<Unit> {
        val own = TestDatabase.config("replay")
        Database(own).use { odb ->
            Migrator(odb, own.embedDim).apply()
            val busFile: Path = own.busFile
            Files.createDirectories(busFile.parent)
            // The real fixture, plus one duplicate id and one malformed line in the middle.
            val lines = fixtureLines()
            val withNoise = lines.take(3) + listOf(lines[1], "{this is not json") + lines.drop(3)
            Files.writeString(busFile, withNoise.joinToString("\n") + "\n")

            val first = BusPipeline.of(own, odb).evalGraph()
            val handedFirst = first.drain()
            val snapshotFirst = snapshotOf(odb)
            val statusFirst = first.status()
            assertThat(handedFirst).isEqualTo(7)
            assertThat(statusFirst.inserted).isEqualTo(6)
            assertThat(statusFirst.duplicates).isEqualTo(1)
            assertThat(statusFirst.malformed).isEqualTo(1)
            assertThat(statusFirst.dbEvents).isEqualTo(6)
            assertThat(statusFirst.lagBytes).isZero

            // Forget the offset (as a lost state dir would) and replay from byte 0.
            Files.deleteIfExists(own.stateDir.resolve("bus-offset.json"))
            val second = BusPipeline.of(own, odb).evalGraph()
            assertThat(second.tailer.offset).isZero
            val handedSecond = second.drain()
            val statusSecond = second.status()
            assertThat(handedSecond).isEqualTo(7)
            assertThat(statusSecond.inserted).isZero
            assertThat(statusSecond.duplicates).isEqualTo(7)
            assertThat(statusSecond.dbEvents).isEqualTo(6)
            assertThat(snapshotOf(odb)).isEqualTo(snapshotFirst)
        }
    }

    private fun snapshotOf(database: Database): Pair<List<String>, String> = runBlocking {
        database.withConnection { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT id, ts, kind, sid, turn, source, payload::text FROM bus_events ORDER BY id").use { rs ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val ids = generateSequence { if (rs.next()) rs else null }.map { row ->
                        for (i in 1..7) digest.update((row.getString(i) ?: "").toByteArray())
                        row.getString(1)
                    }.toList()
                    ids to digest.digest().joinToString("") { "%02x".format(it) }
                }
            }
        }
    }
}
