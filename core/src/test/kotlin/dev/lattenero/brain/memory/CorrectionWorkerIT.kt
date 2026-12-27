package dev.lattenero.brain.memory

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.bus.BusEvent
import dev.lattenero.brain.bus.BusKind
import dev.lattenero.brain.bus.BusEvents
import dev.lattenero.brain.bus.PgBusIngest
import dev.lattenero.brain.chat.ChatException
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.rag.CountingTracer
import kap.CircuitBreaker
import kap.MaxFailures
import kap.RetryAfter
import kap.evalGraph
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The correction flow end to end over a real database (plan U8): a
 * kind=correction bus event lands as a corrections row at the ingest, the
 * worker proposes the rule sentence with a fake judge, blank words close at
 * no-rule without a model call, judge misses retry only up to maxAttempts,
 * provider outages leave rows pending without spending attempts, and a replay
 * adds nothing. ONE FRESH DATABASE PER TEST so no test leaks rows into another.
 * Skips honestly when Postgres is unreachable (TestEnv).
 */
@Tag("integration")
class CorrectionWorkerIT {

    private lateinit var config: Config

    private lateinit var db: Database

    @BeforeEach
    fun up() {
        TestEnv.needPostgres()
        config = TestDatabase.config("correction_worker")
        db = Database(config)
        runBlocking { Migrator(db, config.embedDim).apply() }
    }

    @AfterEach
    fun down() {
        if (::db.isInitialized) db.close()
    }

    private suspend fun CorrectionStore.requireRow(id: String): CorrectionRow =
        requireNotNull(byId(id)) { "expected stored correction $id" }

    private fun correctionEvent(id: String, text: String, minute: Int, kind: String = "steer"): BusEvent {
        val payload = buildJsonObject {
            put("kind", kind)
            put("text", text)
        }
        return BusEvent(
            id = id,
            ts = "2026-11-27T12:%02d:00.000Z".format(minute),
            kind = BusKind.CORRECTION,
            sid = "bot-task-1",
            turn = "7",
            payload = payload,
        )
    }

    private fun worker(
        chat: FakeChatProvider,
        params: CorrectionParams = CorrectionParams(),
    ): CorrectionWorker = CorrectionWorker(
        store = CorrectionStore(db),
        extractor = CorrectionExtractor(
            chat = chat,
            timeout = 1.seconds,
            tracer = CountingTracer(),
            breaker = CircuitBreaker(maxFailures = MaxFailures(100), retryAfter = RetryAfter(1.minutes)),
        ),
        params = params,
    )

    private suspend fun ingest(): PgBusIngest = PgBusIngest.of(db).evalGraph()

    @Test
    fun `a correction event flows from the bus to a proposed row`() = runBlocking<Unit> {
        ingest().handle(listOf(correctionEvent("flow-1", "no, never push without my ok", minute = 1)))
        val store = CorrectionStore(db)
        assertThat(store.pending(10).map { it.id }).contains("flow-1")

        val chat = FakeChatProvider { _, _ -> """{"rule": "Never push without the owner's explicit ok."}""" }
        val report = worker(chat).processOnce()

        assertThat(chat.calls).hasSize(1)
        assertThat(report.scanned).isEqualTo(1)
        assertThat(report.proposed).isEqualTo(1)
        val row = store.requireRow("flow-1")
        assertThat(row.status).isEqualTo("proposed")
        assertThat(row.candidate).isEqualTo("Never push without the owner's explicit ok.")
        assertThat(row.extractedAt).isNotNull
    }

    @Test
    fun `a judge answer with no rule degrades and the row stays pending with its evidence stamp`() = runBlocking<Unit> {
        ingest().handle(listOf(correctionEvent("degraded-1", "use the kap abstractions", minute = 2)))
        val store = CorrectionStore(db)

        val chat = FakeChatProvider { _, _ -> """{"count": 42}""" }
        val report = worker(chat).processOnce()

        assertThat(report.degraded).isEqualTo(1)
        assertThat(report.noRule).isZero()
        val row = store.requireRow("degraded-1")
        assertThat(row.status).isEqualTo("pending")
        assertThat(row.candidate).isEmpty()
        assertThat(row.extractedAt).isNotNull
        assertThat(row.attempts).isEqualTo(1)
    }

    @Test
    fun `a judge that never yields a rule gives up at maxAttempts and never loops again`() = runBlocking<Unit> {
        ingest().handle(listOf(correctionEvent("cap-1", "use the kap abstractions", minute = 2)))
        val store = CorrectionStore(db)
        val chat = FakeChatProvider { _, _ -> """{"count": 42}""" }
        val w = worker(chat, CorrectionParams(batch = 8, maxAttempts = 3))

        val r1 = w.processOnce()
        assertThat(r1.degraded).isEqualTo(1)
        assertThat(r1.noRule).isZero()
        assertThat(store.requireRow("cap-1").attempts).isEqualTo(1)
        assertThat(store.requireRow("cap-1").status).isEqualTo("pending")

        val r2 = w.processOnce()
        assertThat(r2.degraded).isEqualTo(1)
        assertThat(r2.noRule).isZero()
        assertThat(store.requireRow("cap-1").attempts).isEqualTo(2)
        assertThat(store.requireRow("cap-1").status).isEqualTo("pending")

        val r3 = w.processOnce()
        assertThat(r3.degraded).isZero()
        assertThat(r3.noRule).isEqualTo(1)
        val parked = store.requireRow("cap-1")
        assertThat(parked.attempts).isEqualTo(3)
        assertThat(parked.status).isEqualTo("no-rule")
        assertThat(parked.candidate).isEmpty()
        assertThat(chat.calls).hasSize(3)

        // Many more cycles: nothing is scanned, no model call is spent, row stays closed.
        repeat(3) {
            val after = w.processOnce()
            assertThat(after.scanned).isZero()
            assertThat(after.noRule).isZero()
        }
        assertThat(chat.calls).hasSize(3)
        assertThat(store.requireRow("cap-1").status).isEqualTo("no-rule")
    }

    @Test
    fun `a blank-text correction closes as no-rule without a model call and never re-enters the queue`() = runBlocking<Unit> {
        ingest().handle(listOf(correctionEvent("blank-1", "   ", minute = 3)))
        val store = CorrectionStore(db)

        val chat = FakeChatProvider { _, _ -> throw AssertionError("the blank gate must not reach the model") }
        val w = worker(chat)
        val report = w.processOnce()

        assertThat(chat.calls).isEmpty()
        assertThat(report.degraded).isZero()
        assertThat(report.noRule).isEqualTo(1)
        val row = store.requireRow("blank-1")
        assertThat(row.status).isEqualTo("no-rule")
        assertThat(row.candidate).isEmpty()

        repeat(3) {
            assertThat(w.processOnce().scanned).isZero()
        }
        assertThat(store.pending(10)).isEmpty()
        assertThat(chat.calls).isEmpty()
        assertThat(store.requireRow("blank-1").status).isEqualTo("no-rule")
    }

    @Test
    fun `twelve blank stop rows never starve a real correction behind them`() = runBlocking<Unit> {
        // Measured live 2026-12-27: 12 blank stop + 2 blank cancel rows held the front of
        // ORDER BY created_at LIMIT 8 forever, starving real steer corrections for weeks.
        val blanks = (1..12).map { m -> correctionEvent("blank-stop-$m", "", minute = m, kind = "stop") }
        val real = correctionEvent("real-steer", "no, never push without my ok", minute = 13, kind = "steer")
        ingest().handle(blanks + real)
        val store = CorrectionStore(db)
        val chat = FakeChatProvider { _, _ -> """{"rule": "Never push without the owner's explicit ok."}""" }
        val w = worker(chat)

        val p1 = w.processOnce()
        assertThat(p1.scanned).isEqualTo(8)
        assertThat(p1.noRule).isEqualTo(8)
        assertThat(p1.proposed).isZero()
        assertThat(chat.calls).isEmpty()

        val p2 = w.processOnce()
        assertThat(p2.scanned).isEqualTo(5)
        assertThat(p2.noRule).isEqualTo(4)
        assertThat(p2.proposed).isEqualTo(1)
        assertThat(chat.calls).hasSize(1)

        assertThat(w.processOnce().scanned).isZero()
        assertThat(store.pending(10)).isEmpty()
        assertThat(store.requireRow("real-steer").status).isEqualTo("proposed")
        blanks.forEach { e ->
            assertThat(store.requireRow(e.id).status).isEqualTo("no-rule")
        }
    }

    @Test
    fun `a provider outage defers, leaves the row untouched, and the next pass heals it`() = runBlocking<Unit> {
        ingest().handle(listOf(correctionEvent("outage-1", "always run detekt before pushing", minute = 4)))
        val store = CorrectionStore(db)

        val offline = FakeChatProvider { _, _ -> throw ChatException("llm offline") }
        val downReport = worker(offline).processOnce()

        assertThat(downReport.deferred).isEqualTo(1)
        val untouched = store.requireRow("outage-1")
        assertThat(untouched.status).isEqualTo("pending")
        assertThat(untouched.candidate).isNull()
        assertThat(untouched.extractedAt).isNull()
        assertThat(untouched.attempts).isZero()

        // The provider heals: the same pending row is retried and proposed.
        val healed = FakeChatProvider { _, _ -> """{"rule": "Run detekt before every push."}""" }
        val upReport = worker(healed).processOnce()
        assertThat(upReport.proposed).isEqualTo(1)
        assertThat(store.requireRow("outage-1").status).isEqualTo("proposed")
        assertThat(store.requireRow("outage-1").attempts).isZero()
    }

    @Test
    fun `a replayed batch adds no rows and a stamped row is never re-fronted`() = runBlocking<Unit> {
        val bus = ingest()
        val event = correctionEvent("replay-1", "commit and push together", minute = 5)
        bus.handle(listOf(event))
        val store = CorrectionStore(db)
        assertThat(store.pending(10).map { it.id }).contains("replay-1")

        val chat = FakeChatProvider { _, _ -> """{"rule": "Every commit goes with its push."}""" }
        assertThat(worker(chat).processOnce().proposed).isEqualTo(1)

        // The replay: the same event again through the ingest.
        bus.handle(listOf(event))
        assertThat(store.byId("replay-1")!!.status).isEqualTo("proposed")
        assertThat(store.pending(10)).noneMatch { it.id == "replay-1" }
        assertThat(store.listRecent(100).filter { it.id == "replay-1" }).hasSize(1)
    }

    @Test
    fun `the wire fixture decodes through the same bus path`() {
        val line = """{"id":"wire-1","ts":"2026-11-27T12:00:00.000Z","kind":"correction","sid":"s","turn":"9",""" +
            """"source":"bot","payload":{"kind":"stop","text":"stop this line of work"}}"""
        val expected = Json.decodeFromString<BusEvent>(line)
        assertThat(BusEvents.parse(line)).isEqualTo(BusEvents.Parsed.Ok(expected))
        assertThat(expected.kind).isEqualTo(BusKind.CORRECTION)
        assertThat(expected.sid).isEqualTo("s")
        assertThat(expected.turn).isEqualTo("9")
    }

    /** The ingest mirror respects the store's insert-or-ignore law even across separate PgBusIngest instances. */
    @Test
    fun `the store rejects nothing on decide of a missing id`() = runBlocking<Unit> {
        val store = CorrectionStore(db)
        assertThat(store.decide("missing", CorrectionStatus.ACCEPTED, OffsetDateTime.now())).isFalse
    }
}
