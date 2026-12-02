package dev.lattenero.brain.eval

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.chat.FakeChatProvider
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.db.sq.BrainDb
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
 * one question grades ONCE — the sampler returns the oldest row per distinct
 * question, and the younger duplicates leave the queue with the duplicate
 * marker (the measured 29–30/11 defect: one probe literal was 10–11 of the 20
 * nightly-graded cases, two nights running).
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
            at = OffsetDateTime.now(),
        )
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