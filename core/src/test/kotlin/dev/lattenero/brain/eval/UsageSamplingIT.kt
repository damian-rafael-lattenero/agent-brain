package dev.lattenero.brain.eval

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.db.sq.BrainDb
import dev.lattenero.brain.rag.AnswerEvidence
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime

/**
 * The honest usage log's sampling laws, on real Postgres: a probe or eval row
 * never enters the grading queue (it inserts pre-graded at the boundary), and
 * one question + answer status lane grades ONCE — the sampler returns the
 * oldest row per lane, and younger duplicates leave with the duplicate marker.
 * A different answer status is fresh evidence, not a duplicate. The original
 * defect was one probe literal eating 10–11 of 20 nightly cases, two nights running.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UsageSamplingIT {
    private lateinit var db: Database
    private lateinit var brainDb: BrainDb
    private lateinit var usageEval: UsageEval

    private val judge = FakeChatProvider { _, _ -> """{"relevant":[1]}""" }

    @BeforeAll
    fun up() = runBlocking {
        TestEnv.needPostgres()
        db = Database(TestDatabase.config("usagedupes"))
        Migrator(db, 4).apply()
        brainDb = BrainDb(db.pool.asJdbcDriver())
        seedChunk()
        usageEval = UsageEval(db, judge, embedModel = "nomic-test", embedDim = 4)
    }

    @AfterAll
    fun down() {
        db.close()
    }

    private suspend fun seedChunk() {
        val doc = brainDb.ragQueries.upsertDocument(
            source = "usage-dupes", uri = "docs/usage-dupes.md", title = "usage dupes",
            content = "the body", sha = "sha-usage-dupes",
        ).executeAsOne()
        brainDb.ragQueries.insertChunk(
            docId = doc, ordinal = 1, heading = "h1",
            content = "chunk one about the mailbox timeout", contextText = null, embedModel = "nomic-test",
            embedding = "[1,0,0,0]",
        )
    }

    private suspend fun logQuery(
        query: String,
        source: String,
        graded: Boolean,
        verdicts: String?,
        at: OffsetDateTime = OffsetDateTime.now(),
    ) {
        brainDb.ragQueryLogQueries.insertRagQueryLog(
            query = query,
            chunkIds = "[1]",
            topUris = "[\"docs/usage-dupes.md\"]",
            latencyMs = 10,
            source = source,
            graded = graded,
            verdicts = verdicts,
            at = at,
        )
    }

    private suspend fun logAnswer(
        query: String,
        status: String,
        answer: String?,
        at: OffsetDateTime,
        failure: String? = null,
    ) {
        brainDb.ragQueryLogQueries.insertRagAnswerLog(
            query = query,
            chunkIds = "[1]",
            topUris = "[\"docs/usage-dupes.md\"]",
            latencyMs = 10,
            source = "agent",
            graded = false,
            verdicts = null,
            at = at,
            answerStatus = status,
            answerText = answer,
            answerCitations = "[]",
            embedModel = "nomic-test",
            chatModel = "answer-test",
            answerFailure = failure,
        )
    }

    @Test
    fun `an answer status gets its own dedupe lane`() {
        runBlocking {
            val query = "the repeated production answer"
            val at = OffsetDateTime.now()
            logAnswer(query, "grounded", "oldest grounded", at.minusSeconds(60))
            logAnswer(query, "insufficient_evidence", "unknown", at.minusSeconds(40))
            logAnswer(query, "invalid_model_output", null, at.minusSeconds(20), failure = "bad JSON")
            logAnswer(query, "grounded", "younger duplicate", at)
            val judgeCalls = judge.calls.size

            val report = requireNotNull(usageEval.grade(sampleSize = 10))

            assertThat(report.total).isEqualTo(3)
            assertThat(judge.calls).hasSize(judgeCalls + 3)
            assertThat(report.cases.map { it.answerEvidence?.status?.wire }).containsExactlyInAnyOrder(
                "grounded", "insufficient_evidence", "invalid_model_output",
            )
            assertThat(report.cases.single { it.answerEvidence?.status?.wire == "grounded" }.answerEvidence)
                .isEqualTo(
                    AnswerEvidence.Grounded(
                        embedModel = "nomic-test",
                        chatModel = "answer-test",
                        answer = "oldest grounded",
                        citations = emptyList(),
                    ),
                )
            val review = EvalReviewStore(db).pending(EvalReviewStore.MAX_LIMIT).filter { it.runId == report.runId }
            assertThat(review.map { it.caseResult.answerEvidence?.status?.wire }).containsExactlyInAnyOrder(
                "insufficient_evidence", "invalid_model_output",
            )
            assertThat(usageEval.ungradedCount()).isEqualTo(0)
        }
    }

    @Test
    fun `a probe row never enters the queue and a question grades once`() {
        runBlocking {
            logQuery("nushell job mailbox timeout", "probe", graded = true, verdicts = "source probe: evidence")
            logQuery(
                "Nushell Job Mailbox Timeout",
                "agent",
                graded = false,
                verdicts = null,
                at = OffsetDateTime.now().minusSeconds(60),
            )
            logQuery("nushell job mailbox timeout ", "agent", graded = false, verdicts = null)
            logQuery("other real question", "agent", graded = false, verdicts = null)

            val report = requireNotNull(usageEval.grade(sampleSize = 10)) {
                "the sampling grade returned no report over seeded rows"
            }

            // One row per DISTINCT question: the probe is invisible and the
            // case/trailing-space variants of the mailbox question grade once,
            // on the oldest row (the capitalized original). Internal spacing is
            // part of the question — the key is lower(trim-spaces), nothing
            // stronger.
            assertThat(report.total).isEqualTo(2)
            assertThat(report.cases.map { it.question })
                .containsExactly("Nushell Job Mailbox Timeout", "other real question")
            // The distinct-question law's second half: the duplicate left the
            // queue with the marker verdict; nothing is owed afterwards.
            assertThat(usageEval.ungradedCount()).isEqualTo(0)
            assertThat(usageEval.grade(sampleSize = 10)).isNull()
        }
    }
}