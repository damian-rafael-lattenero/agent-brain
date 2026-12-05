package dev.lattenero.brain.eval

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.rag.AnswerEvidence
import dev.lattenero.brain.rag.RetrievalTrace
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime

/** The review ledger's laws over real Postgres: dedupe, order, terminal decisions, ledger hook. */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EvalReviewStoreIT {
    private lateinit var db: Database

    @BeforeAll
    fun up() {
        TestEnv.needPostgres()
        db = Database(TestDatabase.config("eval_review"))
        runBlocking { Migrator(db, 768).apply() }
    }

    @AfterAll
    fun down() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `only failed traced recall cases enqueue, once, in stable case order`() = runBlocking<Unit> {
        val store = EvalReviewStore(db)
        val report = report(
            runId = "11111111-1111-1111-1111-111111111111",
            kind = EvalKind.RECALL,
            cases = listOf(
                failed("b"),
                failed("a"),
                CaseResult(id = "pass", ok = true, durationMs = 1, trace = trace()),
                CaseResult(id = "untraced", ok = false, durationMs = 1, failure = "provider outage"),
            ),
        )

        assertThat(store.enqueue(report)).isEqualTo(2)
        assertThat(store.enqueue(report)).isZero
        val pending = store.pending(EvalReviewStore.MAX_LIMIT).filter { it.runId == report.runId }
        assertThat(pending.map { it.caseId }).containsExactly("a", "b")
        assertThat(store.pendingCount()).isGreaterThanOrEqualTo(2)
    }

    @Test
    fun `non-RAG suites never become review items`() = runBlocking<Unit> {
        val store = EvalReviewStore(db)
        val report = report(
            runId = "22222222-2222-2222-2222-222222222222",
            kind = EvalKind.EXTRACTION,
            cases = listOf(failed("extraction-miss")),
        )

        assertThat(store.enqueue(report)).isZero
    }

    @Test
    fun `a decision is terminal, replay is a no-op and unknown keys answer honestly`() = runBlocking<Unit> {
        val store = EvalReviewStore(db)
        val report = report(
            runId = "33333333-3333-3333-3333-333333333333",
            kind = EvalKind.GROUNDED,
            cases = listOf(failed("first"), failed("second")),
        )
        store.enqueue(report)
        val at = OffsetDateTime.parse("2026-12-04T12:00:00Z")

        assertThat(store.decide(report.runId, "first", ReviewLabel.YES, at))
            .isEqualTo(ReviewDecisionOutcome.Applied)
        assertThat(store.decide(report.runId, "first", ReviewLabel.NO, at))
            .isEqualTo(ReviewDecisionOutcome.AlreadyDecided)
        val first = requireNotNull(store.byKey(report.runId, "first")) { "review row first must exist" }
        assertThat(first.label).isEqualTo(ReviewLabel.YES)
        assertThat(store.byKey(report.runId, "missing")).isNull()
        assertThat(store.decide(report.runId, "missing", ReviewLabel.UNSURE, at))
            .isEqualTo(ReviewDecisionOutcome.Unknown)

        assertThat(store.decide(report.runId, "second", ReviewLabel.UNSURE, at))
            .isEqualTo(ReviewDecisionOutcome.Applied)
        val pending = store.pending(EvalReviewStore.MAX_LIMIT).filter { it.runId == report.runId }
        assertThat(pending).isEmpty()
    }

    @Test
    fun `usage review keeps judged and answer failures but excludes judge outages`() = runBlocking<Unit> {
        val store = EvalReviewStore(db)
        val report = report(
            runId = "55555555-5555-5555-5555-555555555555",
            kind = EvalKind.USAGE,
            cases = listOf(
                failed("judge-outage").copy(trace = null, failure = "judge call failed"),
                failed("judged-miss").copy(trace = null, verdictText = """{"relevant":[]}"""),
                failed("abstain-pass").copy(
                    ok = true,
                    trace = null,
                    answerEvidence = AnswerEvidence.InsufficientEvidence("embed", "chat", "unknown"),
                    verdictText = """{"relevant":[1]}""",
                ),
                failed("invalid-pass").copy(
                    ok = true,
                    trace = null,
                    answerEvidence = AnswerEvidence.InvalidModelOutput("embed", "chat", "bad JSON"),
                    verdictText = """{"relevant":[1]}""",
                ),
                CaseResult(id = "pass", ok = true, durationMs = 1, verdictText = """{"relevant":[1]}"""),
            ),
        )

        assertThat(store.enqueue(report)).isEqualTo(3)
        assertThat(store.pending(EvalReviewStore.MAX_LIMIT).filter { it.runId == report.runId }.map { it.caseId })
            .containsExactly("abstain-pass", "invalid-pass", "judged-miss")
    }

    @Test
    fun `the eval ledger records the run and enqueues its failure in one boundary`() = runBlocking<Unit> {
        val report = report(
            runId = "44444444-4444-4444-4444-444444444444",
            kind = EvalKind.RECALL,
            cases = listOf(failed("ledger-miss")),
        )

        EvalLedger(db, 768).record(report)

        val store = EvalReviewStore(db)
        assertThat(store.pending(10).map { it.caseId }).contains("ledger-miss")
        val stored = requireNotNull(store.byKey(report.runId, "ledger-miss")) { "ledger review row must exist" }
        assertThat(stored.caseResult.question).isEqualTo("q-ledger-miss")
    }

    private fun report(runId: String, kind: EvalKind, cases: List<CaseResult>): EvalReport = EvalReport(
        runId = runId,
        suite = "review-${kind.label}",
        kind = kind,
        axis = kind.axis,
        model = "model",
        provider = "provider",
        embedModel = "embed",
        gate = 0.6,
        passed = cases.count { it.ok },
        total = cases.size,
        ok = false,
        metrics = SuiteMetrics(0, 0, 0, 0, 0.0, true, 0),
        cases = cases,
        startedAt = "2026-12-04T12:00:00Z",
        durationMs = 0,
    )

    private fun failed(id: String): CaseResult = CaseResult(
        id = id,
        ok = false,
        durationMs = 1,
        question = "q-$id",
        expectedUri = "/doc.md",
        trace = trace(),
        failure = "miss",
    )

    private fun trace(): RetrievalTrace = RetrievalTrace(
        legs = emptyList(),
        fused = emptyList(),
        rerankRequested = false,
        reranked = false,
        final = emptyList(),
    )
}
