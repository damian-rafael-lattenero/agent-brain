package dev.lattenero.brain.eval

import dev.lattenero.brain.chat.ChatProvider
import dev.lattenero.brain.chat.JUDGE_CALL_FAILED
import dev.lattenero.brain.chat.call
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.sq.UngradedSample
import dev.lattenero.brain.json.JsonValues
import dev.lattenero.brain.rag.AnswerEvidence
import dev.lattenero.brain.rag.AnswerStatus
import dev.lattenero.brain.rag.Citation
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.OffsetDateTime
import java.util.Locale
import java.util.UUID
import kotlin.time.TimeSource

private const val UNPARSABLE_VERDICT = "unparsable verdict: %s"
private const val NO_RELEVANT_CHUNK = "no served chunk graded relevant"

/**
 * The application-specific eval (the real-questions suite's missing sibling):
 * the PRODUCTION rag_query log, judge-graded. Every case is a query a real
 * caller asked; relevance has no ground truth, so the judge decides which of
 * the served chunks genuinely help — and the case's rank feeds the SAME graded
 * retrieval columns the recall suite reports (MRR, recall@1/@5, nDCG@5).
 *
 * Laws carried over:
 *  - The gate never lies to pass (a low baseline is a finding, not a failure).
 *  - The latency columns are the PRODUCTION retrieval latencies the callers
 *    felt (the log's own `latency_ms`), not the grading call's.
 *  - Evidence is kept: each graded row stores the verdict verbatim.
 *  - The sample is FIFO over DISTINCT QUESTION + ANSWER STATUS lanes: repeated
 *    rows of one outcome grade once, while a grounded answer and an abstention
 *    to the same literal are different evidence. Query-only rows keep the old
 *    question-only lane. Probe and eval rows never enter the queue at all:
 *    they insert pre-graded at the boundary ([dev.lattenero.brain.rag.QuerySource]).
 *  - A chunk pruned since the query grades on what remains; the logged
 *    top_uris are the query's history. A row whose chunks were ALL pruned is
 *    ungradeable, not a miss: it leaves the queue with [PRUNED] as its verdict
 *    and is not scored (measured 26/11: six of twenty rows failed the nightly
 *    after the day's corpus cleanup — none of them a retrieval the judge saw).
 */
class UsageEval(
    private val db: Database,
    private val judge: ChatProvider,
    private val embedModel: String,
    private val embedDim: Int,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** How much grading is owed (the CLI's and the nightly's "is there work" probe). */
    suspend fun ungradedCount(): Long = db.withDriver { brainDb ->
        brainDb.ragQueryLogQueries.countUngraded().executeAsOne()
    }

    /**
     * Grades up to [sampleSize] ungraded rows and records the run in the
     * ledger. Returns null when there is nothing to grade — a zero-case run
     * would be a ledger row that lies.
     */
    suspend fun grade(
        sampleSize: Int = DEFAULT_SAMPLE,
        gate: Double = USAGE_GATE,
        prices: PriceTable = PriceTable.load(),
        runId: String = UUID.randomUUID().toString(),
    ): EvalReport? {
        val rows = db.withDriver { brainDb ->
            brainDb.ragQueryLogQueries.ungradedSample(sampleSize.toLong()).executeAsList()
        }
        val startedAt = OffsetDateTime.now()
        val mark = TimeSource.Monotonic.markNow()
        val cases = rows.map(::logEntry).map { entry -> gradeRow(entry) }
        val durationMs = mark.elapsedNow().inWholeMilliseconds
        // Evidence first, then the ledger: a replayed grade is a no-op
        // (`AND NOT graded`), an at-least-once caller stays honest. A row whose
        // evidence was pruned leaves the queue too, with PRUNED as its verdict.
        cases.forEach { case -> markGraded(case) }
        val graded = cases.filter { it.verdictText != PRUNED }
        // The dedupe law's second half: younger rows of the same question and
        // answer status leave the queue too (pre-graded with the marker verdict,
        // judged_at NULL — never judged, so failedGraded and countGraded never
        // count them). A pruned row's duplicates stay in the queue: ungradeable
        // is not graded.
        graded.forEach { case -> markDuplicatesGraded(case) }
        // Nothing gradeable is nothing to grade: an ungradeable row is not a miss.
        if (graded.isEmpty()) return null
        val passed = graded.count { it.ok }
        val report = EvalReport(
            runId = runId,
            suite = SUITE,
            kind = EvalKind.USAGE,
            axis = EvalAxis.CHAT,
            model = judge.model,
            provider = judge.name,
            embedModel = embedModel,
            chatModel = judge.model,
            gate = gate,
            passed = passed,
            total = graded.size,
            ok = passed.toDouble() / graded.size >= gate,
            metrics = SuiteMetricsCalculator.of(
                graded, EvalKind.USAGE, prices,
                ModelIdentity(model = judge.model, provider = judge.name, embedModel = embedModel),
                durationMs,
            ),
            cases = graded,
            startedAt = startedAt.toString(),
            durationMs = durationMs,
        )
        EvalLedger(db, embedDim).record(report)
        return report
    }

    /** The SQL row parsed once into typed values before grading. */
    private data class UsageLogEntry(
        val rowId: Long,
        val query: String,
        val chunkIds: List<Long>,
        val topUris: List<String>,
        val latencyMs: Int,
        val answer: AnswerEvidence?,
    ) {
        fun gradingFailure(failure: String): CaseResult = CaseResult(
            id = rowId.toString(),
            ok = false,
            durationMs = latencyMs.toLong(),
            tokensEstimated = true,
            question = query,
            answerEvidence = answer,
            failure = failure,
        )
    }

    private fun logEntry(row: UngradedSample): UsageLogEntry = UsageLogEntry(
        rowId = row.id,
        query = row.query,
        chunkIds = decodeLongs(row.chunk_ids),
        topUris = decodeStrings(row.top_uris),
        latencyMs = row.latency_ms,
        answer = answerEvidence(row),
    )

    private fun answerEvidence(row: UngradedSample): AnswerEvidence? {
        val statusText = row.answer_status ?: return null
        val status = requireNotNull(AnswerStatus.parse(statusText)) { "unknown answer status $statusText" }
        val embedModel = requireNotNull(row.embed_model) { "answer row ${row.id} has no embed model" }
        val chatModel = requireNotNull(row.chat_model) { "answer row ${row.id} has no chat model" }
        return when (status) {
            AnswerStatus.GROUNDED -> AnswerEvidence.Grounded(
                embedModel = embedModel,
                chatModel = chatModel,
                answer = requireNotNull(row.answer_text) { "grounded answer row ${row.id} has no text" },
                citations = decodeCitations(requireNotNull(row.answer_citations)),
            )
            AnswerStatus.INSUFFICIENT_EVIDENCE -> AnswerEvidence.InsufficientEvidence(
                embedModel = embedModel,
                chatModel = chatModel,
                answer = requireNotNull(row.answer_text) { "abstention row ${row.id} has no text" },
            )
            AnswerStatus.INVALID_MODEL_OUTPUT -> AnswerEvidence.InvalidModelOutput(
                embedModel = embedModel,
                chatModel = chatModel,
                failure = requireNotNull(row.answer_failure) { "invalid answer row ${row.id} has no failure" },
            )
        }
    }

    private fun decodeCitations(text: String): List<Citation> =
        json.decodeFromString(ListSerializer(Citation.serializer()), text)

    /** One logged query → one judge call → one case. The case's rank feeds the graded retrieval columns. */
    private suspend fun gradeRow(entry: UsageLogEntry): CaseResult {
        val byId: Map<Long, GradedChunk> = db.withDriver { brainDb ->
            brainDb.ragQueries.chunksByIds(entry.chunkIds.toTypedArray()).executeAsList()
                .associate { it.id to GradedChunk(it.id, it.uri, it.content) }
        }
        val chunks = entry.chunkIds.mapNotNull(byId::get)
        if (chunks.isEmpty()) {
            val verdict = if (entry.chunkIds.isEmpty()) NO_SERVED_CHUNKS else PRUNED
            return CaseResult(
                id = entry.rowId.toString(),
                ok = false,
                durationMs = entry.latencyMs.toLong(),
                tokensEstimated = true,
                question = entry.query,
                relevantCount = if (entry.chunkIds.isEmpty()) 0 else null,
                answerEvidence = entry.answer,
                verdictText = verdict,
                failure = verdict,
            )
        }
        val user = renderGradingContext(entry.query, chunks)
        return judge.call { completeJson(SYSTEM, user, SCHEMA) }.fold(
            answered = { result ->
                try {
                    val verdict = UsageVerdict.parse(result.text, chunks.size)
                    CaseResult(
                        id = entry.rowId.toString(),
                        ok = verdict.ranks.isNotEmpty(),
                        durationMs = entry.latencyMs.toLong(),
                        promptTokens = result.promptTokens?.toLong() ?: Tokens.estimate(SYSTEM) + Tokens.estimate(user),
                        completionTokens = result.completionTokens?.toLong() ?: Tokens.estimate(result.text),
                        tokensEstimated = result.promptTokens == null || result.completionTokens == null,
                        question = entry.query,
                        topUri = entry.topUris.firstOrNull(),
                        rank = verdict.ranks.firstOrNull(),
                        relevantCount = verdict.ranks.size,
                        answerEvidence = entry.answer,
                        verdictText = result.text.take(VERDICT_EVIDENCE_CAP),
                        failure = if (verdict.ranks.isEmpty()) NO_RELEVANT_CHUNK else null,
                    )
                } catch (e: IllegalArgumentException) {
                    entry.gradingFailure(UNPARSABLE_VERDICT.format(Locale.ROOT, e.message))
                }
            },
            failed = { failure ->
                entry.gradingFailure(failure.text(JUDGE_CALL_FAILED))
            },
        )
    }

    private suspend fun markGraded(case: CaseResult) {
        val id = case.id.toLongOrNull() ?: return
        db.withDriver { brainDb ->
            brainDb.ragQueryLogQueries.markGraded(
                id = id,
                relevantCount = case.relevantCount,
                firstRelevantRank = case.rank,
                verdicts = case.verdictText,
                judgedAt = OffsetDateTime.now(),
            )
        }
    }

    /**
     * The dedupe law's second half: every YOUNGER ungraded row of the same
     * question AND answer status leaves the queue with the duplicate marker.
     * A different answer outcome is fresh evidence, never a duplicate. The
     * question key is SQL's own normalization (`lower(btrim(...))`) mirrored
     * in Kotlin for the bind — the dialect cannot parse a bind inside a function
     * call — and [questionKey] is that mirror, pinned to agree with SQL by law tests.
     */
    private suspend fun markDuplicatesGraded(case: CaseResult) {
        val keepId = case.id.toLongOrNull() ?: return
        val question = case.question ?: return
        val duplicateIds: List<Long> = db.withDriver { brainDb ->
            brainDb.ragQueryLogQueries.ungradedDuplicateIds(
                normalized = questionKey(question),
                answerStatus = case.answerEvidence?.status?.wire,
                keepId = keepId,
            ).executeAsList()
        }
        duplicateIds.forEach { id ->
            db.withDriver { brainDb ->
                brainDb.ragQueryLogQueries.markDuplicateGraded(DUPLICATE_VERDICT, id)
            }
        }
    }

    /** One served chunk as the judge sees it. */
    private data class GradedChunk(val id: Long, val uri: String, val content: String)

    private fun renderGradingContext(question: String, chunks: List<GradedChunk>): String = buildString {
        append("QUESTION: ").append(question).append("\n\nCONTEXT:\n")
        chunks.forEachIndexed { index, chunk ->
            append(index + 1).append(". [").append(chunk.uri).append("] ")
            append(chunk.content.replace("\n", " ")).append('\n')
        }
    }

    private fun decodeLongs(text: String): List<Long> = runCatching {
        json.decodeFromString(ListSerializer(Long.serializer()), text)
    }.getOrElse { emptyList() }

    private fun decodeStrings(text: String): List<String> = runCatching {
        json.decodeFromString(ListSerializer(String.serializer()), text)
    }.getOrElse { emptyList() }

    /** The judge's verdict: which 1-based chunks genuinely help. Out-of-range indices are noise, dropped. */
    data class UsageVerdict(val ranks: List<Int>) {
        companion object {
            private val json = Json { ignoreUnknownKeys = true }

            fun parse(text: String, k: Int): UsageVerdict {
                val root = json.parseToJsonElement(text).jsonObject
                val relevant = root["relevant"]?.jsonArray ?: throw IllegalArgumentException("missing 'relevant'")
                val ranks = relevant.mapNotNull(JsonValues::intOrNull)
                    .filter { it in 1..k }
                    .distinct()
                    .sorted()
                return UsageVerdict(ranks)
            }
        }
    }

    companion object {
        const val SUITE = "usage"
        const val DEFAULT_SAMPLE = 20

        /**
         * The baseline gate, chosen where an honest judge-graded hit-rate
         * should sit (the curated suites sit at 0.8–0.9 under ground truth).
         * The first live baseline may move it — as a reviewable diff, never a
         * silent relaxation.
         */
        const val USAGE_GATE = 0.7

        /** A real retrieval failure: the caller was served no chunks at all. */
        const val NO_SERVED_CHUNKS = "no evidence: retrieval served zero chunks"

        /** The verdict kept on a row whose served chunks were all pruned: ungradeable, never a miss. */
        const val PRUNED = "pruned: none of the logged chunks survived re-materialization"

        /**
         * The marker verdict on a graded question's younger duplicate rows:
         * evidence of dedupe, not a judged verdict.
         */
        const val DUPLICATE_VERDICT = "duplicate: graded once, on the question's oldest ungraded row"

        /**
         * The question key: SQL's `lower(btrim(query))` mirrored in Kotlin for
         * binds (the dialect cannot parse lower(btrim(:query))). Trim of
         * SPACES only — btrim's exact contract — then lowercase. The sampling
         * IT pins the Kotlin twin to the SQL twin on real Postgres.
         */
        internal fun questionKey(q: String): String = q.trim(' ').lowercase()

        private const val VERDICT_EVIDENCE_CAP = 400

        private const val SYSTEM =
            "You grade retrieval relevance for a developer's personal knowledge RAG. " +
                "Given a question and the numbered chunks the system served, return JSON only: " +
                "{\"relevant\": [int]} — the 1-based indices of the chunks that genuinely help answer " +
                "the question. Judge content, not wording; an empty array is a valid verdict."

        private val SCHEMA: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("relevant") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "integer") }
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("relevant")) })
        }
    }
}
