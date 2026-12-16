package dev.lattenero.brain.rag

import dev.lattenero.brain.db.Database
import kap.Kap
import kap.bestEffort
import kap.evalGraph
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime
import java.util.Locale

private const val INSERT_FAILED_LINE = "rag query log: the insert failed (%s) — the query was still served"
private const val EVIDENCE_VERDICT_LINE = "source %s: logged as evidence, never a usage case"

/**
 * The application-specific eval's raw material: every REAL query the HTTP
 * boundary serves lands here (query, served chunk ids, the latency the caller
 * felt). The answer lane adds its outcome, text, citations, model identities
 * and contract failure, including zero-hit abstentions. The in-process eval
 * CLI never touches this logger — its queries grade against ground truth;
 * production queries have no ground truth and are graded by the judge over
 * this evidence ([dev.lattenero.brain.eval.UsageEval]).
 *
 * The source ([QuerySource]) decides the row's grading fate: an agent row
 * enters the usage queue (`graded = FALSE`); a probe or eval row is evidence
 * only — it inserts PRE-GRADED with a marker verdict, so the sampler, the
 * doctor's denominator and the doctor's failures never count it.
 *
 * Logging is best-effort BY DESIGN: a failed insert is a stderr line and the
 * query still answers — an observability write must never break the serve
 * path it observes.
 */
class RagQueryLogger(private val db: Database) {
    private val json = Json

    private data class LogEntry(
        val query: String,
        val hits: List<Hit>,
        val latencyMs: Long,
        val source: QuerySource,
        val answer: AnswerEvidence? = null,
    )

    /** Retrieval-only rows retain the historical behavior: empty hit lists are not logged. */
    suspend fun log(query: String, hits: List<Hit>, latencyMs: Long, source: QuerySource = QuerySource.Agent) {
        if (hits.isEmpty()) return
        write(LogEntry(query, hits, latencyMs, source))
    }

    /** Answer rows always land, including zero-hit abstentions and invalid model output. */
    suspend fun log(attempt: AnswerAttempt, latencyMs: Long, source: QuerySource = QuerySource.Agent) {
        val retrieval = attempt.retrieval
        write(
            LogEntry(
                query = retrieval.searched ?: retrieval.query,
                hits = retrieval.hits,
                latencyMs = latencyMs,
                source = source,
                answer = attempt.evidence,
            ),
        )
    }

    /**
     * Best-effort by construction: kap's bestEffort turns any insert failure
     * shape (SQL state, pool exhaustion, serialization) into a stderr line and
     * rethrows cancellation untouched (plan U15) — the query was still served.
     */
    private suspend fun write(entry: LogEntry) {
        Kap { insert(entry) }
            .bestEffort { error -> System.err.println(INSERT_FAILED_LINE.format(Locale.ROOT, error.message)) }
            .evalGraph()
    }

    private suspend fun insert(entry: LogEntry) {
        val entersQueue: Boolean = entry.source == QuerySource.Agent
        val chunkIds: String = json.encodeToString(
            ListSerializer(Long.serializer()),
            entry.hits.map { it.chunkId.value },
        )
        val topUris: String = json.encodeToString(
            ListSerializer(String.serializer()),
            entry.hits.map { it.uri },
        )
        val latencyMs = entry.latencyMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val verdicts = if (entersQueue) {
            null
        } else {
            EVIDENCE_VERDICT_LINE.format(Locale.ROOT, entry.source.wire)
        }
        val at = OffsetDateTime.now()
        db.withDriver { brainDb ->
            val answer = entry.answer
            if (answer == null) {
                brainDb.ragQueryLogQueries.insertRagQueryLog(
                    query = entry.query,
                    chunkIds = chunkIds,
                    topUris = topUris,
                    latencyMs = latencyMs,
                    source = entry.source.wire,
                    graded = !entersQueue,
                    verdicts = verdicts,
                    at = at,
                )
            } else {
                val answerLog = answer.log()
                brainDb.ragQueryLogQueries.insertRagAnswerLog(
                    query = entry.query,
                    chunkIds = chunkIds,
                    topUris = topUris,
                    latencyMs = latencyMs,
                    source = entry.source.wire,
                    graded = !entersQueue,
                    verdicts = verdicts,
                    at = at,
                    answerStatus = answerLog.status.wire,
                    answerText = answerLog.text,
                    answerCitations = json.encodeToString(
                        ListSerializer(Citation.serializer()),
                        answerLog.citations,
                    ),
                    embedModel = answer.embedModel,
                    chatModel = answer.chatModel,
                    answerFailure = answerLog.failure,
                )
            }
        }
    }
}
