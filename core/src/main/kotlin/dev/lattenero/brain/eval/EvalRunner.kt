package dev.lattenero.brain.eval

import dev.lattenero.brain.Brain
import dev.lattenero.brain.chat.CHAT_CALL_FAILED
import dev.lattenero.brain.chat.call
import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.embeddings.ProviderFailure
import dev.lattenero.brain.embeddings.classifyProviderFailure
import dev.lattenero.brain.embeddings.isTransient
import dev.lattenero.brain.io.FileIO
import dev.lattenero.brain.memory.MemoryExtractor
import dev.lattenero.brain.memory.Transcript
import dev.lattenero.brain.rag.AnswerEvidence
import dev.lattenero.brain.rag.AnswerService
import dev.lattenero.brain.rag.Hit
import dev.lattenero.brain.rag.QueryRequest
import dev.lattenero.brain.rag.RetrievalTrace
import kap.Kap
import kap.Resource
import kap.bracket
import kap.evalGraph
import kap.recover
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val RECALL_CASE_LOG = "eval {}: case {}/{} rank={} {} ms"
private const val RECALL_DEFERRED_LOG = "eval {}: case {}/{} deferred (transient provider failure): {}"
private const val RECALL_BOTH_PASSES_FAILED = "transient provider failure on both passes: %s"
private const val RECALL_LOGGER_NAME = "agent-brain.eval.recall"
private const val NO_RANK = "-"
private const val DROP_DATABASE_LINE = "DROP DATABASE IF EXISTS %s WITH (FORCE)"
private const val DROP_LOG = "eval: dropping throwaway database {}"
private const val DROP_FAILED_LINE = "eval: could not drop %s: %s"
private const val CORPUS_REMOVE_LOG = "eval: removing eval corpus tree {}"
private const val CORPUS_REMOVE_FAILED_LINE = "eval: could not remove the corpus tree %s: %s"
private const val EVAL_LOGGER_NAME = "agent-brain.eval"
private const val CORPUS_NOT_REMOVED_LINE = "eval: corpus tree %s was not fully removed"

private val log = LoggerFactory.getLogger(EVAL_LOGGER_NAME)

/** One graded case: the verdict plus every number the report needs, flat so JSON and SQL agree. */
@Serializable
data class CaseResult(
    val id: String,
    val ok: Boolean,
    val durationMs: Long,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val tokensEstimated: Boolean = false,
    val question: String? = null,
    val expectedUri: String? = null,
    /** Canonical URI rank inside the existing top-5 gate; null means the gate fails. */
    val rank: Int? = null,
    /** Multi-URI answer rank across the returned depth; any curated expected URI counts. */
    val answerRank: Int? = null,
    /** Multi-URI answer at the same top-5 window as the canonical gate. */
    val answerAtK: Boolean? = null,
    /** Exact canonical URI anywhere in the candidate depth (50). */
    val candidateRank: Int? = null,
    /** First evidence-bearing hit in the candidate depth; null when no hit carries every needle. */
    val evidenceCandidateRank: Int? = null,
    val topUri: String? = null,
    /** Recall: whether the TOP hit contains a needle (the original support@1 signal). */
    val supported: Boolean? = null,
    /** Recall: the first rank whose content contains a needle; null when no hit does. */
    val supportRank: Int? = null,
    /** Recall: whether ANY returned hit contains a needle; null when the case declares none. */
    val supportedAtK: Boolean? = null,
    /** Recall: where the expected evidence existed, fused and landed in the final order. */
    val trace: RetrievalTrace? = null,
    val citedUris: List<String> = emptyList(),
    val answer: String? = null,
    val facts: Int = 0,
    val decisions: Int = 0,
    val preferences: Int = 0,
    val summary: String? = null,
    /** Contradiction suites: the judge's word and the word the case expected. */
    val verdict: String? = null,
    val expectedVerdict: String? = null,
    /** Memory suites: how many graph neighbors traveled with the hit. */
    val relatedHits: Int? = null,
    /** Abstention suites: true when the expected answer is absence, not a hit. */
    val abstained: Boolean? = null,
    /** Usage suites: how many of the served chunks the judge graded relevant. */
    val relevantCount: Int? = null,
    /** Production answer attempts: complete served evidence or the invalid-output failure. */
    val answerEvidence: AnswerEvidence? = null,
    /** Usage suites: the judge's verdict verbatim (capped evidence, also stored on the log row). */
    val verdictText: String? = null,
    val failure: String? = null,
)

/** One suite run against one model: the verdict, the aggregates and every case. */
@Serializable
data class EvalReport(
    val runId: String,
    val suite: String,
    val kind: EvalKind,
    val axis: EvalAxis,
    val model: String,
    val provider: String,
    val embedModel: String,
    val gate: Double,
    val passed: Int,
    val total: Int,
    val ok: Boolean,
    /** Primary product gate: a curated answer-owning document in the top 5. */
    val answerGate: Double? = null,
    val answerPassed: Int? = null,
    val answerChecked: Int? = null,
    val answerOk: Boolean? = null,
    /** Primary product gate: a top-5 hit carries the answer evidence. */
    val evidenceGate: Double? = null,
    val evidencePassed: Int? = null,
    val evidenceChecked: Int? = null,
    val evidenceOk: Boolean? = null,
    /** The depth-50 gate: evidence-bearing candidates (multi-URI/needle reach). Null when the suite declares none. */
    val candidateGate: Double? = null,
    val candidatePassed: Int? = null,
    val candidateChecked: Int? = null,
    val candidateOk: Boolean? = null,
    val metrics: SuiteMetrics,
    val cases: List<CaseResult>,
    val startedAt: String,
    val durationMs: Long,
    val matrixId: String? = null,
    val chatModel: String? = null,
    val rerank: Boolean = false,
    /** Which second stage rode: listwise | cross | cross_then_listwise. */
    val rerankStage: String? = null,
)

/**
 * The knobs of one run that are not its config or its suite: the grade, the
 * price table, the ledger identity and the clock. Injected (plan E7), so a
 * test can freeze time and a matrix can share one matrix id.
 */
data class EvalOptions(
    val gate: Double,
    val prices: PriceTable = PriceTable.load(),
    val matrixId: String? = null,
    val runId: String = UUID.randomUUID().toString(),
    val timeSource: TimeSource = TimeSource.Monotonic,
    val wallClock: () -> Instant = Instant::now,
    val rerank: Boolean = false,
    /** The second stage the config named when the run started; null on chat-free lanes. */
    val rerankStage: String? = null,
    /** Adds the HyDE hypothesis leg to every recall query; chat-free lanes ignore it. */
    val hyde: Boolean = false,
    /** The deterministic lane: no restatement, decomposition or reranker model call. */
    val chatFree: Boolean = false,
    /** Arms the production-depth pass with the OR-lexeme leg the candidate pass already uses. */
    val relaxed: Boolean = false,
)

/**
 * One suite, one model, one fresh database when the suite needs vectors.
 * Every effect is an injected parameter (plan E7): the config, the suite, the
 * [EvalOptions] (grade, prices, ledger identity, clock) — nothing reads a clock
 * inside. The temp corpus is a [Resource] ([evalCorpus]), removed on release
 * whether the run succeeds, fails or is cancelled, and the throwaway database
 * too.
 */
class EvalRunner(
    private val config: Config,
    private val suite: EvalSuite,
    private val options: EvalOptions = EvalOptions(gate = suite.gate),
    /** Where the run is recorded: the deployment's database, even when [config] points at a throwaway one. */
    private val ledger: Config = config,
    /** The E2 memory legs (memory + contradiction), seeded and graded by their own class. */
    private val legs: MemoryEvalLegs = MemoryEvalLegs(),
) {

    /** The admin connection through the same kap bracket as everything else (plan B2): close in NonCancellable. */
    private suspend fun <T> withAdminConnection(block: (Connection) -> T): T =
        bracket(
            acquire = { DriverManager.getConnection(config.pgUrl, config.pgUser, config.pgPassword) },
            use = { conn -> Kap { block(conn) } },
            release = { it.close() },
        ).evalGraph()

    /**
     * A fresh database per run, as a [Resource] (plan B2): the corpus and its
     * vectors never leak between suites or models. The drop is deterministic
     * (not a shutdown hook: test workers may never exit cleanly) and quiet — a
     * failed drop is a stderr line, never a masked eval result.
     */
    private fun freshEvalDatabase(): Resource<String> = Resource(
        acquire = {
            val name = "agent_brain_eval_" + UUID.randomUUID().toString().replace("-", "").take(8)
            withAdminConnection { conn -> conn.createStatement().use { it.execute("CREATE DATABASE $name") } }
            name
        },
        release = { name ->
            Kap {
                log.info(DROP_LOG, name)
                withAdminConnection { conn ->
                    conn.createStatement().use { it.execute(DROP_DATABASE_LINE.format(Locale.ROOT, name)) }
                }
                Unit
            }
                .recover { error ->
                    System.err.println(DROP_FAILED_LINE.format(Locale.ROOT, name, error.message))
                }
                .evalGraph()
        },
    )

    suspend fun run(): EvalReport {
        suite.validate()
        val startedAt = options.wallClock()
        val mark = options.timeSource.markNow()
        val report = when {
            !suite.kind.usesFreshDatabase ->
                Brain.resource(config).use { brain -> extractionReport(brain, startedAt, mark) }
            // A live suite (the English-corpus work of 26/11): the production store as
            // it stands — nothing is migrated, indexed or seeded, the questions are
            // asked and graded, and the run lands in the ledger like any other.
            suite.live ->
                Brain.resource(config).use { brain ->
                    val cases = when (suite.kind) {
                        EvalKind.RECALL -> recallCases(brain)
                        EvalKind.GROUNDED -> groundedCases(brain)
                        else -> error("live suite ${suite.name} has unsupported kind ${suite.kind}")
                    }
                    report(cases, startedAt, mark, identityFor(brain))
                }
            else -> freshEvalDatabase().use { name ->
                val evalConfig = config.copy(pgUrl = config.pgUrl.substringBeforeLast('/') + "/" + name)
                Brain.resource(evalConfig).use { brain -> databaseReport(brain, startedAt, mark) }
            }
        }
        Database(ledger).use { db ->
            EvalLedger(db, ledger.embedDim).record(report)
        }
        return report
    }

    /** The fresh-database legs: corpus retrieval (recall/grounded) or the seeded memory legs (memory/contradiction). */
    private suspend fun databaseReport(brain: Brain, startedAt: Instant, mark: TimeMark): EvalReport {
        brain.migrator.apply()
        val seededIds: List<Long> = when {
            suite.kind.indexesCorpus -> {
                retrievalReport(brain)
                emptyList()
            }
            else -> legs.seed(brain, suite)
        }
        val cases = when (suite.kind) {
            EvalKind.RECALL -> recallCases(brain)
            EvalKind.GROUNDED -> groundedCases(brain)
            EvalKind.MEMORY -> legs.memoryCases(brain, suite)
            EvalKind.CONTRADICTION -> legs.contradictionCases(brain, suite, seededIds)
            EvalKind.USAGE -> error("usage grading samples the production log; it never runs as a suite")
            EvalKind.SHADOW -> error("shadow grading samples the bus past a cursor; it never runs as a suite")
            EvalKind.EXTRACTION -> error("an extraction suite does not use a database")
        }
        return report(cases, startedAt, mark, identityFor(brain))
    }

    private suspend fun retrievalReport(brain: Brain) {
        // The corpus lives in a bracketed temp tree: indexed inside the bracket, removed on release.
        // macOS hands out /var/folders (a symlink of /private/var/...): normalize or the glob
        // never matches the walked paths.
        val indexed = evalCorpus().use { corpusDir ->
            brain.indexer.indexGlobs(listOf("${corpusDir.toRealPath()}/*.md"))
        }
        check(indexed.failed.isEmpty() && indexed.indexed > 0) {
            "eval: the fixture corpus did not index (${indexed.failed})"
        }
    }

    /**
     * The chat axis is the model under test for grounded/contradiction; embeddings
     * for recall/memory (the embed model is context, reported separately).
     */
    private fun identityFor(brain: Brain): ModelIdentity {
        val chatAxis = suite.kind == EvalKind.GROUNDED || suite.kind == EvalKind.CONTRADICTION
        return ModelIdentity(
            model = if (chatAxis) brain.chat.model else brain.provider.model,
            provider = if (chatAxis) brain.chat.name else brain.provider.name,
            embedModel = brain.provider.model,
            chatModel = brain.chat.model,
        )
    }

    private suspend fun extractionReport(brain: Brain, startedAt: Instant, mark: TimeMark): EvalReport {
        val extractionCases = suite.cases.mapNotNull { it.extractionOrNull() }
        val cases = extractionCases.map { extractionCase(brain, it) }
        val identity = ModelIdentity(
            model = brain.chat.model,
            provider = brain.chat.name,
            embedModel = brain.provider.model,
            chatModel = brain.chat.model,
        )
        return report(cases, startedAt, mark, identity)
    }

    /** Canonical rank@5 at production depth, then the same query at candidate depth 50 for reach. */
    private suspend fun recallCases(brain: Brain): List<CaseResult> = RecallGrader(suite, options).grade(brain)

    /** Retrieval plus one composed answer: a turn as the bot's caller would spend it. */
    private suspend fun groundedCases(brain: Brain): List<CaseResult> =
        suite.cases.mapNotNull { it.groundedOrNull() }.map { case ->
            val mark = options.timeSource.markNow()
            val hits = brain.rag.query(QueryRequest(case.question, k = case.k)).hits
            val user = renderContext(case.question, hits)
            brain.chat.call { completeJson(GROUNDED_SYSTEM, user, GROUNDED_SCHEMA) }.fold(
                answered = { result ->
                    val answer = EvalAssertions.parseGrounded(result.text)
                    val check = EvalAssertions.grounded(case, hits, answer)
                    CaseResult(
                        id = case.id,
                        ok = check.ok,
                        durationMs = mark.elapsedNow().inWholeMilliseconds,
                        promptTokens = result.promptTokens?.toLong()
                            ?: Tokens.estimate(GROUNDED_SYSTEM) + Tokens.estimate(user),
                        completionTokens = result.completionTokens?.toLong() ?: Tokens.estimate(result.text),
                        tokensEstimated = result.promptTokens == null || result.completionTokens == null,
                        question = case.question,
                        expectedUri = case.uri,
                        supported = check.answerSupports,
                        citedUris = check.citedUris,
                        answer = answer?.answer,
                        failure = check.failure,
                    )
                },
                failed = { failure ->
                    CaseResult(
                        id = case.id,
                        ok = false,
                        durationMs = mark.elapsedNow().inWholeMilliseconds,
                        tokensEstimated = true,
                        question = case.question,
                        expectedUri = case.uri,
                        failure = failure.text(CHAT_CALL_FAILED),
                    )
                },
            )
        }

    /** The production prompt, schema and parse bins: one raw call per case, no retries, so latency is the call's. */
    private suspend fun extractionCase(brain: Brain, case: ExtractionCase): CaseResult {
        val transcript = Transcript(
            eventId = "eval-${case.id}",
            sessionId = "eval",
            turnId = case.id,
            source = "eval",
            prompt = case.prompt,
            reply = case.reply,
            tools = case.tools,
            title = case.title,
        )
        val user = transcript.render(MemoryExtractor.TRANSCRIPT_CAP)
        val mark = options.timeSource.markNow()
        return brain.chat.call {
            completeJson(MemoryExtractor.SYSTEM_PROMPT, user, MemoryExtractor.SCHEMA)
        }.fold(
            answered = { result ->
                val check = EvalAssertions.extraction(case.expect, MemoryExtractor.parseBins(result.text))
                CaseResult(
                    id = case.id,
                    ok = check.ok,
                    durationMs = mark.elapsedNow().inWholeMilliseconds,
                    promptTokens = result.promptTokens?.toLong()
                        ?: Tokens.estimate(MemoryExtractor.SYSTEM_PROMPT) + Tokens.estimate(user),
                    completionTokens = result.completionTokens?.toLong() ?: Tokens.estimate(result.text),
                    tokensEstimated = result.promptTokens == null || result.completionTokens == null,
                    facts = check.facts,
                    decisions = check.decisions,
                    preferences = check.preferences,
                    summary = check.summary,
                    failure = check.failure,
                )
            },
            failed = { failure ->
                CaseResult(
                    id = case.id,
                    ok = false,
                    durationMs = mark.elapsedNow().inWholeMilliseconds,
                    tokensEstimated = true,
                    failure = failure.text(CHAT_CALL_FAILED),
                )
            },
        )
    }

    private fun report(
        cases: List<CaseResult>,
        startedAt: Instant,
        mark: TimeMark,
        identity: ModelIdentity,
    ): EvalReport {
        val durationMs = mark.elapsedNow().inWholeMilliseconds
        val passed = cases.count { it.ok }
        val metrics = SuiteMetricsCalculator.of(cases, suite.kind, options.prices, identity, durationMs)
        val candidateGate = suite.candidateGate
        val candidateChecked = metrics.candidateChecked
        val candidatePassed = metrics.candidateEvidenceAt50
        val answerGate = suite.answerGate
        val answerChecked = metrics.answerChecked
        val answerPassed = metrics.answerSupportedAt5
        val evidenceGate = suite.evidenceGate
        val evidenceChecked = metrics.evidenceChecked
        val evidencePassed = metrics.evidenceSupported
        return EvalReport(
            runId = options.runId,
            suite = suite.name,
            kind = suite.kind,
            axis = suite.axis,
            model = identity.model,
            provider = identity.provider,
            embedModel = identity.embedModel,
            chatModel = identity.chatModel,
            gate = options.gate,
            passed = passed,
            total = cases.size,
            ok = cases.isNotEmpty() && passed.toDouble() / cases.size >= options.gate,
            answerGate = answerGate,
            answerPassed = answerPassed,
            answerChecked = answerChecked,
            answerOk = gateOk(answerGate, answerPassed, answerChecked),
            evidenceGate = evidenceGate,
            evidencePassed = evidencePassed,
            evidenceChecked = evidenceChecked,
            evidenceOk = gateOk(evidenceGate, evidencePassed, evidenceChecked),
            candidateGate = candidateGate,
            candidatePassed = candidatePassed,
            candidateChecked = candidateChecked,
            candidateOk = gateOk(candidateGate, candidatePassed, candidateChecked),
            metrics = metrics,
            cases = cases,
            startedAt = startedAt.toString(),
            durationMs = durationMs,
            matrixId = options.matrixId,
            rerank = options.rerank,
            rerankStage = options.rerankStage,
        )
    }

    companion object {
        const val RECALL_K = 5
        const val CANDIDATE_K = 50
        const val GROUNDED_SYSTEM = AnswerService.SYSTEM
        val GROUNDED_SCHEMA = AnswerService.SCHEMA

        /** The production renderer is the eval renderer: the model sees the same numbered context. */
        fun renderContext(question: String, hits: List<Hit>): String = AnswerService.renderContext(question, hits)

        /**
         * The fixture corpus as a [Resource] (plan E7): the temp tree is created
         * and filled on acquire, and removed on release — success, failure or
         * cancellation — so an eval run never leaks corpus files into the
         * system temp directory. A jar cannot list a directory: the corpus
         * ships with an explicit index (same rule as migrations).
         */
        internal fun evalCorpus(): Resource<Path> = Resource(
            acquire = {
                val dir = Files.createTempDirectory("agent-brain-eval-corpus")
                val loader = ClassLoader.getSystemClassLoader()
                loader.getResourceAsStream("eval/corpus/index.txt")?.bufferedReader()?.use { reader ->
                    reader.readLines().filter { it.endsWith(".md") }.forEach { name ->
                        val content = loader.getResourceAsStream("eval/corpus/$name")
                            ?: error("eval: the corpus file $name is missing from the classpath")
                        content.use { Files.write(dir.resolve(name), it.readAllBytes()) }
                    }
                } ?: error("eval: the corpus index eval/corpus/index.txt is missing from the classpath")
                dir
            },
            release = { dir ->
                log.info(CORPUS_REMOVE_LOG, dir)
                val removed = FileIO.deleteRecursively(dir).getOrElse { e ->
                    System.err.println(CORPUS_REMOVE_FAILED_LINE.format(Locale.ROOT, dir, e.message))
                    false
                }
                if (!removed) System.err.println(CORPUS_NOT_REMOVED_LINE.format(Locale.ROOT, dir))
            },
        )

        /** The single-run artifact: header, gate, aggregates and the per-case table that matches the suite kind. */
        fun markdown(report: EvalReport): String = buildString {
            val stage = if (report.rerank) " · rerank(${report.rerankStage ?: "listwise"})" else ""
            appendLine("# eval: ${report.suite} (${report.kind.label}) · ${report.model} (${report.provider})$stage")
            appendLine()
            val matrix = report.matrixId?.let { " · matrix $it" }.orEmpty()
            appendLine("- run: ${report.runId}$matrix")
            appendLine("- started: ${report.startedAt} · ${report.durationMs} ms")
            gateLines(report).forEach { appendLine(it) }
            appendLine("- ${metricsLine(report)}")
            report.metrics.supportChecked?.let {
                appendLine("- citation support@1: ${report.metrics.supported}/$it top hits contain a needle")
            }
            report.metrics.evidenceChecked?.takeIf { report.evidenceGate == null }?.let {
                appendLine(
                    "- evidence support@5: ${report.metrics.evidenceSupported}/$it " +
                        "cases had a supporting hit in the top 5",
                )
            }
            report.metrics.answerChecked?.takeIf { report.answerGate == null }?.let {
                appendLine("- multi-URI answer@5: ${report.metrics.answerSupportedAt5}/$it cases")
            }
            report.metrics.candidateChecked?.let {
                appendLine(
                    "- candidates@50: exact canonical ${report.metrics.candidateTargetAt50}/$it · " +
                        "evidence ${report.metrics.candidateEvidenceAt50}/$it",
                )
            }
            report.metrics.abstentionChecked?.let {
                val stale = report.metrics.staleAnswers ?: 0
                appendLine("- abstention: ${it - stale}/$it clean · stale answers $stale")
            }
            report.metrics.retrieval?.let { r ->
                appendLine(
                    "- retrieval: MRR ${formatScore(r.mrr)} · recall@1 ${formatScore(r.recall1)} · " +
                        "recall@5 ${formatScore(r.recall5)} · nDCG@5 ${formatScore(r.ndcg5)}",
                )
            }
            appendLine()
            appendLine(casesMarkdown(report))
        }

        /** The gate header lines; a suite that declares no product gate keeps the canonical line only. */
        private fun gateLines(report: EvalReport): List<String> = buildList {
            report.answerGate?.let { threshold ->
                add(
                    verdictLine(
                        "product answer@5",
                        report.answerPassed,
                        report.answerChecked,
                        threshold,
                        report.answerOk,
                    ),
                )
            }
            report.evidenceGate?.let { threshold ->
                add(
                    verdictLine(
                        "product evidence@5",
                        report.evidencePassed,
                        report.evidenceChecked,
                        threshold,
                        report.evidenceOk,
                    ),
                )
            }
            report.candidateGate?.let { threshold ->
                add(
                    verdictLine(
                        "candidate evidence@50",
                        report.candidatePassed,
                        report.candidateChecked,
                        threshold,
                        report.candidateOk,
                    ),
                )
            }
            add(
                "- **canonical target@5: ${report.passed}/${report.total} " +
                    "passed (gate ${report.gate}) → ${verdict(report.ok)}**",
            )
        }

        private fun verdictLine(
            label: String,
            passed: Int?,
            checked: Int?,
            threshold: Double,
            ok: Boolean?,
        ): String = "- **$label: $passed/$checked (gate $threshold) → ${verdict(ok == true)}**"

        private fun verdict(ok: Boolean): String = if (ok) "PASS" else "FAIL"

        /** The latency/tokens/cost line shared by the single-run and matrix artifacts. */
        fun metricsLine(report: EvalReport): String {
            val metrics = report.metrics
            val tokens = "tokens ${metrics.promptTokens} in / ${metrics.completionTokens} out"
            val cost = if (metrics.costKnown) {
                "cost ${formatUsd(metrics.costUsd)} USD"
            } else {
                "cost unknown (no declared price for ${report.provider}:${report.model})"
            }
            val estimated = if (report.cases.any { it.tokensEstimated }) " (embedding tokens estimated)" else ""
            return "latency p50 ${metrics.p50Ms} ms · p95 ${metrics.p95Ms} ms · $tokens$estimated · $cost"
        }

        fun casesMarkdown(report: EvalReport): String = when (report.kind) {
            EvalKind.RECALL -> table(RECALL_HEADER, report.cases.map(::recallRow))
            EvalKind.USAGE -> table(
                listOf("query", "first relevant rank", "relevant of served"),
                report.cases.map { row ->
                    listOf(row.question, row.rank?.toString(), row.relevantCount?.toString())
                },
            )
            EvalKind.SHADOW -> table(
                listOf("turn", "score", "reason", "reply"),
                report.cases.map { row ->
                    listOf(row.id, row.verdict, row.summary, row.answer)
                },
            )
            EvalKind.GROUNDED -> table(
                listOf("case", "question", "expected", "cited", "answer"),
                report.cases.map { row ->
                    listOf(
                        row.id,
                        row.question,
                        row.expectedUri?.substringAfterLast('/'),
                        row.citedUris.joinToString(",") { it.substringAfterLast('/') },
                        row.answer ?: row.failure,
                    )
                },
            )
            EvalKind.EXTRACTION -> table(
                listOf("case", "facts", "decisions", "preferences", "summary", "failure"),
                report.cases.map { row ->
                    listOf(
                        row.id,
                        row.facts.toString(),
                        row.decisions.toString(),
                        row.preferences.toString(),
                        row.summary,
                        row.failure,
                    )
                },
            )
            else -> MemoryEvalLegs.markdown(report)
        }

        internal fun table(header: List<String>, rows: List<List<String?>>): String = buildString {
            appendLine("| ${header.joinToString(" | ")} |")
            appendLine("|${header.joinToString("|") { "---" }}|")
            for (row in rows) {
                appendLine("| ${row.joinToString(" | ") { cell(it) }} |")
            }
        }

        private fun cell(value: String?): String =
            (value ?: "-").replace("|", "\\|").replace("\n", " ").take(MAX_CELL)
    }
}

private val RECALL_HEADER = listOf(
    "case",
    "question",
    "expected",
    "rank@5",
    "answer@5",
    "candidate@50",
    "evidence@50",
    "top hit",
    "support@1",
    "support@5",
)

private fun recallRow(row: CaseResult): List<String?> = listOf(
    row.id,
    row.question,
    row.expectedUri?.substringAfterLast('/'),
    row.rank?.toString(),
    row.answerAtK?.let { if (it) "yes" else "no" },
    row.candidateRank?.toString(),
    row.evidenceCandidateRank?.let { "rank $it" },
    row.topUri?.substringAfterLast('/'),
    row.supported?.let { if (it) "yes" else "no" },
    row.supportedAtK?.let { if (it) "rank ${row.supportRank}" else "no" },
)

/** The two retrieval depths and the document texts one recall case needs. */
private data class RecallInputs(
    val canonicalHits: List<Hit>,
    val trace: RetrievalTrace,
    val candidateHits: List<Hit>,
    val durationMs: Long,
    val evidenceDocuments: Map<Long, String>,
)

/** One recall grading outcome: graded now, or deferred to the second pass by a transient provider failure. */
private sealed interface RecallGrade {
    fun <R> fold(onGraded: (Graded) -> R, onDeferred: (Deferred) -> R): R

    data class Graded(val index: Int, val result: CaseResult) : RecallGrade {
        override fun <R> fold(onGraded: (Graded) -> R, onDeferred: (Deferred) -> R): R = onGraded(this)
    }

    data class Deferred(val index: Int, val case: RecallCase, val providerFailure: ProviderFailure) : RecallGrade {
        override fun <R> fold(onGraded: (Graded) -> R, onDeferred: (Deferred) -> R): R = onDeferred(this)
    }
}

/**
 * The recall legs. Every case is graded once; a case the provider failed
 * TRANSIENTLY (429/5xx/transport) is graded a SECOND time after the suite's
 * other cases, so the spacing is the suite's own work — no timer, no sleep
 * (owner law 2026-12-08). A second failure grades the case as failed with the
 * provider's words; nothing is ever silently dropped.
 */
private class RecallGrader(private val suite: EvalSuite, private val options: EvalOptions) {
    private val log = LoggerFactory.getLogger(RECALL_LOGGER_NAME)

    suspend fun grade(brain: Brain): List<CaseResult> {
        val cases = suite.cases.mapNotNull { it.recallOrNull() }
        val graded = mutableMapOf<Int, CaseResult>()
        val deferred = mutableListOf<Int>()
        cases.forEachIndexed { index, case ->
            gradeOne(brain, case, index, cases.size).fold(
                onGraded = { graded[it.index] = it.result },
                onDeferred = { deferred += it.index },
            )
        }
        for (index in deferred) {
            val case = cases[index]
            gradeOne(brain, case, index, cases.size).fold(
                onGraded = { graded[index] = it.result },
                onDeferred = { failure ->
                    graded[index] = CaseResult(
                        id = case.id,
                        ok = false,
                        durationMs = 0,
                        question = case.question,
                        expectedUri = case.uri,
                        failure = RECALL_BOTH_PASSES_FAILED.format(Locale.ROOT, failure.providerFailure.reason),
                    )
                },
            )
        }
        return cases.indices.map { graded.getValue(it) }
    }

    /** One recall case, or the transient provider failure that defers it to the second pass. */
    @Suppress("TooGenericExceptionCaught") // edge classification: non-transient failures rethrow untouched
    private suspend fun gradeOne(brain: Brain, case: RecallCase, index: Int, total: Int): RecallGrade =
        try {
            val result = recallCase(case, inputs(brain, case))
            log.info(
                RECALL_CASE_LOG,
                suite.name,
                index + 1,
                total,
                result.rank ?: NO_RANK,
                result.durationMs,
            )
            RecallGrade.Graded(index, result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val failure = classifyProviderFailure(error)
            if (failure.isTransient) {
                log.warn(
                    RECALL_DEFERRED_LOG,
                    suite.name,
                    index + 1,
                    total,
                    failure.reason,
                )
                RecallGrade.Deferred(index, case, failure)
            } else {
                throw error
            }
        }

    /** The two retrievals one recall case needs, at production depth and at candidate depth. */
    private suspend fun inputs(brain: Brain, case: RecallCase): RecallInputs {
        val mark = options.timeSource.markNow()
        val retrieval = if (options.chatFree) brain.kernelRag else brain.rag
        val request = QueryRequest(
            case.question,
            k = EvalRunner.RECALL_K,
            rerank = !options.chatFree && options.rerank,
            iterate = !options.chatFree && suite.iterate,
            hyde = !options.chatFree && options.hyde,
            relaxed = options.relaxed,
        )
        val canonical = retrieval.execute(request)
        val durationMs = mark.elapsedNow().inWholeMilliseconds
        // Candidate reach is a generation metric: the reranker grades the
        // canonical top-five path, never the depth-50 pool it is measured against.
        val candidate = retrieval.execute(request.copy(k = EvalRunner.CANDIDATE_K, relaxed = true, rerank = false))
        val evidenceDocs = brain.ragDocuments.contents(
            (canonical.response.hits + candidate.response.hits).map { it.docId.value }.toSet(),
        )
        return RecallInputs(
            canonicalHits = canonical.response.hits,
            trace = canonical.trace,
            candidateHits = candidate.response.hits,
            durationMs = durationMs,
            evidenceDocuments = evidenceDocs,
        )
    }
}

/** One recall case as a pure projection of production-depth and candidate-depth hits. */
private fun recallCase(
    case: RecallCase,
    inputs: RecallInputs,
): CaseResult {
    val canonicalHits = inputs.canonicalHits
    val candidateHits = inputs.candidateHits
    val evidenceDocuments = inputs.evidenceDocuments
    val canonicalRank = rankOf(canonicalHits) { it.uri.endsWith(case.uri) }
    val answerRank = rankOf(canonicalHits) { hit -> case.expectedUris.any { hit.uri.endsWith(it) } }
    val rank = canonicalRank?.takeIf { it <= EvalRunner.RECALL_K }
    val top = canonicalHits.firstOrNull()
    val supported = top?.let { hit ->
        if (case.needles.isEmpty()) null else EvalAssertions.supports(hit.content, case.needles)
    }
    val supportRank = documentEvidenceRank(canonicalHits, case.needles, evidenceDocuments)
    val supportedAtK = if (case.needles.isEmpty()) null else supportRank != null && supportRank <= EvalRunner.RECALL_K
    return CaseResult(
        id = case.id,
        ok = EvalAssertions.recall(rank),
        durationMs = inputs.durationMs,
        promptTokens = Tokens.estimate(case.question),
        tokensEstimated = true,
        question = case.question,
        expectedUri = case.uri,
        rank = rank,
        answerRank = answerRank,
        answerAtK = answerRank?.let { it <= EvalRunner.RECALL_K },
        candidateRank = rankOf(candidateHits) { it.uri.endsWith(case.uri) },
        evidenceCandidateRank = documentEvidenceRank(candidateHits, case.needles, evidenceDocuments),
        topUri = top?.uri,
        supported = supported,
        supportRank = supportRank,
        supportedAtK = supportedAtK,
        trace = inputs.trace,
        failure = if (rank == null) {
            recallFailure(case.uri, inputs.trace, EvalRunner.RECALL_K, canonicalRank, answerRank)
        } else {
            null
        },
    )
}

/**
 * Zero disables an optional gate, including when its evidence is unmeasured.
 * An absent threshold stays null; a positive threshold without facts fails.
 */
internal fun gateOk(threshold: Double?, passed: Int?, checked: Int?): Boolean? = when (threshold) {
    null -> null
    0.0 -> true
    else -> checked != null && checked > 0 && passed != null && passed.toDouble() / checked >= threshold
}

private fun rankOf(hits: List<Hit>, predicate: (Hit) -> Boolean): Int? =
    hits.indexOfFirst(predicate).takeIf { it >= 0 }?.plus(1)

/**
 * Document-level evidence: a citation points at a whole document, so the
 * needles are checked against that document's text, not the one chunk the
 * retrieval happened to select. This is what lets a question whose answer
 * spans chunks grade truthfully; the top-1 [CaseResult.supported] column
 * remains the strict served-context signal.
 */
internal fun documentEvidenceRank(
    hits: List<Hit>,
    needles: List<String>,
    documents: Map<Long, String>,
): Int? {
    if (needles.isEmpty()) return null
    val supportedDocs = hits.mapNotNull { hit ->
        val text = documents[hit.docId.value] ?: return@mapNotNull null
        if (needles.all { text.contains(it, ignoreCase = true) }) hit.docId else null
    }.toSet()
    return rankOf(hits) { it.docId in supportedDocs }
}

/** The failure line names where an expected URI was lost: canonical candidate, answer, leg, fused stage. */
private fun recallFailure(
    expectedUri: String,
    trace: RetrievalTrace,
    k: Int,
    candidateRank: Int?,
    answerRank: Int?,
): String {
    val legRank = trace.bestLegRank(expectedUri)?.toString() ?: "absent"
    val fusedRank = trace.fusedRank(expectedUri)?.toString() ?: "absent"
    val topUri = trace.final.firstOrNull()?.uri ?: "none"
    return "expected $expectedUri in the top $k, top hit was $topUri; " +
        "canonical candidate $candidateRank, answer $answerRank, leg $legRank, fused $fusedRank"
}

private const val MAX_CELL = 160
