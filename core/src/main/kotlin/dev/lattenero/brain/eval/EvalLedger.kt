package dev.lattenero.brain.eval

import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.db.sq.Eval_runs
import dev.lattenero.brain.json.JsonValues
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.UUID

/** One persisted run, in the shape the CLI and `/eval/latest` answer with. */
@Serializable
data class StoredRun(
    val runId: String? = null,
    val matrixId: String? = null,
    val suite: String,
    val kind: String,
    val axis: String,
    val model: String,
    val provider: String,
    val passed: Int,
    val total: Int,
    val gate: Double,
    val ok: Boolean,
    val p50Ms: Int? = null,
    val p95Ms: Int? = null,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val costUsd: Double = 0.0,
    val costKnown: Boolean = true,
    val startedAt: String? = null,
    val ts: String? = null,
    val detail: JsonElement? = null,
)

/**
 * The ledger: `eval_runs` in the MAIN database, where every other brain fact
 * lives. A run is one row (verdict, aggregates, the whole report as `detail`);
 * a matrix is the rows that share a `matrix_id`. Reads are plain SQL, so the
 * bot can ask "what did the last extraction matrix say?" without running an
 * eval.
 */
class EvalLedger(private val db: Database, private val embedDim: Int) {
    private val json = Json { ignoreUnknownKeys = true }
    private val reviews = EvalReviewStore(db)

    /** Applies pending migrations then inserts the run; the row is the durable artifact. */
    suspend fun record(report: EvalReport) {
        Migrator(db, embedDim).apply()
        db.withDriver { brainDb ->
            brainDb.transaction {
                brainDb.evalRunsQueries.insertEvalRun(
                    suite = report.suite,
                    model = report.model,
                    provider = report.provider,
                    passed = report.passed,
                    total = report.total,
                    costUsd = BigDecimal.valueOf(report.metrics.costUsd),
                    detail = json.encodeToString(EvalReport.serializer(), report),
                    runId = UUID.fromString(report.runId),
                    matrixId = report.matrixId?.let(UUID::fromString),
                    kind = report.kind.label,
                    axis = report.axis.label,
                    gate = report.gate,
                    ok = report.ok,
                    tokensPrompt = report.metrics.promptTokens,
                    tokensCompletion = report.metrics.completionTokens,
                    costKnown = report.metrics.costKnown,
                    p50Ms = report.metrics.p50Ms.toInt(),
                    p95Ms = report.metrics.p95Ms.toInt(),
                    durationMs = report.durationMs.toInt(),
                    startedAt = OffsetDateTime.parse(report.startedAt),
                )
                reviews.enqueueWithin(brainDb, report)
            }
        }
    }

    /**
     * A metric run the suites do not produce (U22): the fleet's scripts measure
     * first-pass and rumbo against the session store and hand the row over.
     * The same table, the same invariants — a generated runId when the caller
     * omits one, `now` when it omits startedAt — and the same read shape back.
     */
    suspend fun recordMetric(run: StoredRun): StoredRun {
        Migrator(db, embedDim).apply()
        val runId = run.runId?.let(UUID::fromString) ?: UUID.randomUUID()
        val startedAt = run.startedAt?.let(OffsetDateTime::parse) ?: OffsetDateTime.now()
        db.withDriver { brainDb ->
            brainDb.evalRunsQueries.insertEvalRun(
                suite = run.suite,
                model = run.model,
                provider = run.provider,
                passed = run.passed,
                total = run.total,
                costUsd = BigDecimal.valueOf(run.costUsd),
                detail = run.detail?.let { json.encodeToString(JsonElement.serializer(), it) } ?: "{}",
                runId = runId,
                matrixId = run.matrixId?.let(UUID::fromString),
                kind = run.kind,
                axis = run.axis,
                gate = run.gate,
                ok = run.ok,
                tokensPrompt = run.promptTokens,
                tokensCompletion = run.completionTokens,
                costKnown = run.costKnown,
                p50Ms = run.p50Ms ?: 0,
                p95Ms = run.p95Ms ?: 0,
                durationMs = 0,
                startedAt = startedAt,
            )
        }
        return run.copy(runId = runId.toString(), startedAt = startedAt.toInstant().toString())
    }

    /** The most recent runs, newest first; [matrix] answers the rows of the newest matrix instead. */
    suspend fun latest(suite: String? = null, matrix: Boolean = false, limit: Int = DEFAULT_LIMIT): List<StoredRun> {
        val capped = limit.coerceIn(1, MAX_LIMIT).toLong()
        return db.withDriver { brainDb ->
            if (matrix) {
                val matrixId = brainDb.evalRunsQueries.newestMatrixId().executeAsOneOrNull()
                    ?: return@withDriver emptyList()
                // ::uuid cast typed the bind as UUID: same value, same SQL semantics.
                brainDb.evalRunsQueries.latestOfMatrix(UUID.fromString(matrixId), capped).executeAsList().map(::row)
            } else if (suite.isNullOrBlank()) {
                brainDb.evalRunsQueries.latestAll(capped).executeAsList().map(::row)
            } else {
                brainDb.evalRunsQueries.latestOfSuite(suite, capped).executeAsList().map(::row)
            }
        }
    }

    private fun row(r: Eval_runs): StoredRun = StoredRun(
        runId = r.run_id,
        matrixId = r.matrix_id,
        suite = r.suite,
        kind = r.kind,
        axis = r.axis,
        model = r.model,
        provider = r.provider,
        passed = r.passed,
        total = r.total,
        gate = r.gate,
        ok = r.ok,
        p50Ms = r.p50_ms,
        p95Ms = r.p95_ms,
        promptTokens = r.tokens_prompt,
        completionTokens = r.tokens_completion,
        costUsd = r.cost_usd.toDouble(),
        costKnown = r.cost_known,
        startedAt = r.started_at?.toInstant()?.toString(),
        ts = r.ts.toInstant().toString(),
        detail = JsonValues.parseOrNull(r.detail),
    )

    companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 200
    }
}

/** The terminal view of the ledger: the same table the markdown artifacts show, for past runs. */
object EvalLedgerMarkdown {
    fun render(runs: List<StoredRun>): String = buildString {
        appendLine("| suite | model | pass/total | gate | p50 ms | p95 ms | tokens in | tokens out | cost USD | ts |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|")
        for (run in runs) {
            val cost = if (run.costKnown) formatUsd(run.costUsd) else "unknown"
            appendLine(
                "| ${run.suite} | ${run.model} | ${run.passed}/${run.total} | ${run.gate} | " +
                    "${run.p50Ms ?: "-"} | ${run.p95Ms ?: "-"} | ${run.promptTokens} | " +
                    "${run.completionTokens} | $cost | ${run.ts ?: "-"} |",
            )
        }
    }
}
