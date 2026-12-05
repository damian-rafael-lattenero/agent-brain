package dev.lattenero.brain.rag

import dev.lattenero.brain.db.Database
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime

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
     * The catch is generic ON PURPOSE: the law is "never break the serve path",
     * and any failure shape (SQL state, pool exhaustion, serialization) must
     * degrade to a stderr line. The CE arm comes first (plan U15) and
     * rethrows — a cancelled caller never reads a swallowed cancellation.
     * The suppression is the audit's receipt: the generic catch IS the
     * contract here, not a shortcut.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun write(entry: LogEntry) {
        val entersQueue: Boolean = entry.source == QuerySource.Agent
        try {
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
                "source ${entry.source.wire}: logged as evidence, never a usage case"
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
                    brainDb.ragQueryLogQueries.insertRagAnswerLog(
                        query = entry.query,
                        chunkIds = chunkIds,
                        topUris = topUris,
                        latencyMs = latencyMs,
                        source = entry.source.wire,
                        graded = !entersQueue,
                        verdicts = verdicts,
                        at = at,
                        answerStatus = answer.status.wire,
                        answerText = (answer as? AnswerEvidence.Served)?.answer,
                        answerCitations = json.encodeToString(
                            ListSerializer(Citation.serializer()),
                            (answer as? AnswerEvidence.Grounded)?.citations.orEmpty(),
                        ),
                        embedModel = answer.embedModel,
                        chatModel = answer.chatModel,
                        answerFailure = (answer as? AnswerEvidence.InvalidModelOutput)?.failure,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            System.err.println("rag query log: the insert failed (${e.message}) — the query was still served")
        }
    }
}
