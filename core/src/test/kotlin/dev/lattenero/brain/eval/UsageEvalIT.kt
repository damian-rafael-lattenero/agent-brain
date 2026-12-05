package dev.lattenero.brain.eval

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.db.sq.BrainDb
import dev.lattenero.brain.rag.AnswerEvidence
import dev.lattenero.brain.rag.Citation
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime

/**
 * The application-specific eval's laws (the judge-graded production log): a
 * served chunk that grades relevant makes the case ok and feeds the graded
 * retrieval columns with the PRODUCTION latency; an unparsable verdict is an
 * honest case failure, never a crash; evidence lands on the row (graded,
 * verdict verbatim); a graded row never grades twice; a zero-sample run
 * returns null instead of a lying ledger row. Block-bodied tests throughout —
 * an expression-bodied test returns the assert and JUnit skips it silently
 * (the house gate [TestMethodsReturnUnitGate] says so loudly).
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UsageEvalIT {
    private lateinit var db: Database
    private lateinit var brainDb: BrainDb
    private lateinit var usageEval: UsageEval

    private val judge = FakeChatProvider { _, _ -> """{"relevant":[1,3]}""" }

    @BeforeAll
    fun up() = runBlocking {
        TestEnv.needPostgres()
        db = Database(TestDatabase.config("usage"))
        Migrator(db, 4).apply()
        brainDb = BrainDb(db.pool.asJdbcDriver())
        seedChunks()
        usageEval = UsageEval(db, judge, embedModel = "nomic-test", embedDim = 4)
    }

    @AfterAll
    fun down() {
        db.close()
    }

    private suspend fun seedChunks() {
        val doc = brainDb.ragQueries.upsertDocument(
            source = "usage-test", uri = "docs/usage-test.md", title = "usage test",
            content = "the body", sha = "sha-usage",
        ).executeAsOne()
        for (ordinal in 1..3) {
            brainDb.ragQueries.insertChunk(
                docId = doc, ordinal = ordinal, heading = "h$ordinal",
                content = "chunk $ordinal content about usage eval", contextText = null, embedModel = "nomic-test",
                embedding = "[1,0,0,0]",
            )
        }
    }

    private suspend fun logQuery(query: String, ids: List<Long>, latency: Int) {
        brainDb.ragQueryLogQueries.insertRagQueryLog(
            query = query,
            chunkIds = ids.joinToString(",", "[", "]"),
            topUris = ids.joinToString(",", "[", "]") { "\"docs/usage-test.md\"" },
            latencyMs = latency,
            source = "agent",
            graded = false,
            verdicts = null,
            at = OffsetDateTime.now(),
        )
    }

    private suspend fun logAnswer(
        query: String,
        ids: List<Long>,
        status: String,
        answer: String?,
        citations: String = "[]",
        failure: String? = null,
    ) {
        brainDb.ragQueryLogQueries.insertRagAnswerLog(
            query = query,
            chunkIds = ids.joinToString(",", "[", "]"),
            topUris = ids.joinToString(",", "[", "]") { "\"docs/usage-test.md\"" },
            latencyMs = 20,
            source = "agent",
            graded = false,
            verdicts = null,
            at = OffsetDateTime.now(),
            answerStatus = status,
            answerText = answer,
            answerCitations = citations,
            embedModel = "nomic-test",
            chatModel = "answer-test",
            answerFailure = failure,
        )
    }

    @Test
    fun `a graded run scores the production latencies and rides the ledger`() {
        runBlocking {
            logQuery("what grades the usage eval?", listOf(1, 2), latency = 25)
            logQuery("second real query", listOf(2, 3), latency = 45)

            val report = usageEval.grade(sampleSize = 10)!!

            assertThat(report.suite).isEqualTo(UsageEval.SUITE)
            assertThat(report.kind).isEqualTo(EvalKind.USAGE)
            assertThat(report.total).isEqualTo(2)
            // The judge's indices are POSITIONS in the served list, not chunk
            // ids: {"relevant":[1,3]} clamps to [1] on a 2-chunk row → rank 1
            // for both rows.
            assertThat(report.cases.map { it.rank }).containsExactly(1, 1)
            assertThat(report.cases.map { it.relevantCount }).containsExactly(1, 1)
            assertThat(report.passed).isEqualTo(2)
            assertThat(report.ok).isTrue()
            // The latency columns are the PRODUCTION latencies (25/45), not the judge's.
            assertThat(report.metrics.p50Ms).isEqualTo(25L)
            assertThat(report.metrics.p95Ms).isEqualTo(45L)
            // The graded retrieval columns ride for free: MRR = 1.0.
            assertThat(report.metrics.retrieval).isNotNull()
            assertThat(report.metrics.retrieval!!.mrr).isEqualTo(1.0)

            val runs = EvalLedger(db, 4).latest(suite = UsageEval.SUITE)
            assertThat(runs).hasSize(1)
            assertThat(runs.single().ok).isTrue()
        }
    }

    @Test
    fun `a graded row never grades twice and an empty log answers null`() {
        runBlocking {
            assertThat(usageEval.ungradedCount()).isEqualTo(0)
            assertThat(usageEval.grade(sampleSize = 10)).isNull()
        }
    }

    @Test
    fun `a row whose chunks were all pruned is skipped, not failed, and leaves the queue`() {
        runBlocking {
            logQuery("query whose chunks vanished", listOf(9999), latency = 12)
            logQuery("query whose chunks survived", listOf(1, 2), latency = 30)
            val report = usageEval.grade(sampleSize = 2)!!
            // Only what the judge saw is scored: one gradeable row, one pass.
            assertThat(report.total).isEqualTo(1)
            assertThat(report.passed).isEqualTo(1)
            assertThat(report.ok).isTrue()
            assertThat(report.cases.single().question).isEqualTo("query whose chunks survived")
            // The pruned row left the queue too, with the pruned verdict as its evidence.
            assertThat(usageEval.ungradedCount()).isEqualTo(0)
            assertThat(usageEval.grade(sampleSize = 2)).isNull()
        }
    }

    @Test
    fun `a sample made only of pruned rows is nothing to grade, and it still leaves the queue`() {
        runBlocking {
            logQuery("another query whose chunks vanished", listOf(9998), latency = 10)
            assertThat(usageEval.ungradedCount()).isEqualTo(1)
            assertThat(usageEval.grade(sampleSize = 2)).isNull()
            assertThat(usageEval.ungradedCount()).isEqualTo(0)
        }
    }

    @Test
    fun `an unparsable verdict is a case failure, not a crash`() {
        runBlocking {
            val rambler = UsageEval(
                db, FakeChatProvider { _, _ -> "the judge rambled instead of JSON" },
                embedModel = "nomic-test", embedDim = 4,
            )
            logQuery("the unparsable verdict query", listOf(1, 2), latency = 9)
            val report = rambler.grade(sampleSize = 1)!!
            val case = report.cases.single()
            assertThat(case.ok).isFalse()
            assertThat(case.failure).contains("unparsable verdict")
            // Evidence still lands: the row is graded, so a broken judge cannot spin.
            assertThat(usageEval.ungradedCount()).isEqualTo(0)
        }
    }

    @Test
    fun `production answer evidence survives grading and drives review independently`() {
        runBlocking {
            val citations = """
                [{"uri":"docs/usage-test.md","title":"usage test","heading":"h1","ordinal":1,"score":0.5}]
            """.trimIndent()
            logAnswer("the grounded production answer", listOf(1, 2), "grounded", "Grounded answer", citations)
            logAnswer("the abstaining production answer", listOf(1, 2), "insufficient_evidence", "Unknown")
            logAnswer(
                "the invalid production answer", listOf(1, 2), "invalid_model_output", null,
                failure = "model returned prose",
            )
            logAnswer("the zero-hit production answer", emptyList(), "insufficient_evidence", "Unknown")
            val judgeCalls = judge.calls.size

            val report = requireNotNull(usageEval.grade(sampleSize = 10))

            assertThat(report.total).isEqualTo(4)
            assertThat(report.passed).isEqualTo(3)
            assertThat(judge.calls).hasSize(judgeCalls + 3)
            val cases = report.cases.associateBy { it.question }
            assertThat(cases.getValue("the grounded production answer").answerEvidence).isEqualTo(
                AnswerEvidence.Grounded(
                    embedModel = "nomic-test",
                    chatModel = "answer-test",
                    answer = "Grounded answer",
                    citations = listOf(Citation("docs/usage-test.md", "usage test", "h1", 1, 0.5)),
                ),
            )
            assertThat(cases.getValue("the abstaining production answer").answerEvidence).isEqualTo(
                AnswerEvidence.InsufficientEvidence(
                    embedModel = "nomic-test",
                    chatModel = "answer-test",
                    answer = "Unknown",
                ),
            )
            assertThat(cases.getValue("the invalid production answer").answerEvidence).isEqualTo(
                AnswerEvidence.InvalidModelOutput(
                    embedModel = "nomic-test",
                    chatModel = "answer-test",
                    failure = "model returned prose",
                ),
            )
            val zeroHit = cases.getValue("the zero-hit production answer")
            assertThat(zeroHit.ok).isFalse()
            assertThat(zeroHit.relevantCount).isZero()
            assertThat(zeroHit.verdictText).isEqualTo(UsageEval.NO_SERVED_CHUNKS)

            val review = EvalReviewStore(db).pending(EvalReviewStore.MAX_LIMIT).filter { it.runId == report.runId }
            assertThat(review.map { it.caseResult.question }).containsExactlyInAnyOrder(
                "the abstaining production answer",
                "the invalid production answer",
                "the zero-hit production answer",
            )
            assertThat(review.map { it.label }).containsOnlyNulls()
        }
    }

    @Test
    fun `verdict parse laws - range, dedup, unparsable`() {
        assertThat(UsageEval.UsageVerdict.parse("""{"relevant":[1,3]}""", 5).ranks).containsExactly(1, 3)
        // Out-of-range and duplicates are noise, dropped; the rest sorted.
        assertThat(UsageEval.UsageVerdict.parse("""{"relevant":[0,2,2,9]}""", 5).ranks).containsExactly(2)
        assertThat(UsageEval.UsageVerdict.parse("""{"relevant":[]}""", 5).ranks).isEmpty()
        assertThatThrownBy { UsageEval.UsageVerdict.parse("not json at all", 5) }
            .hasMessageContaining("not json at all")
        assertThatThrownBy { UsageEval.UsageVerdict.parse("""{"other":[]}""", 5) }
            .hasMessage("missing 'relevant'")
    }
}
