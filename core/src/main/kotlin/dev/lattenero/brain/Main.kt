package dev.lattenero.brain

import dev.lattenero.brain.config.Config
import dev.lattenero.brain.http.BrainServer
import dev.lattenero.brain.http.HttpClients
import dev.lattenero.brain.http.ReadyResponse
import dev.lattenero.brain.http.responseJson
import org.slf4j.LoggerFactory
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import dev.lattenero.brain.bus.BusStatus
import dev.lattenero.brain.bus.BusTransport
import dev.lattenero.brain.bus.KafkaBridge
import dev.lattenero.brain.bus.KafkaTopics
import dev.lattenero.brain.memory.MemoryKind
import dev.lattenero.brain.memory.CorrectionStatus
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.eval.CorpusDoctor
import dev.lattenero.brain.eval.EvalLedger
import dev.lattenero.brain.eval.EvalLedgerMarkdown
import dev.lattenero.brain.eval.EvalMatrixMarkdown
import dev.lattenero.brain.eval.EvalMatrixReport
import dev.lattenero.brain.eval.EvalMatrixRunner
import dev.lattenero.brain.eval.EvalOptions
import dev.lattenero.brain.eval.EvalReport
import dev.lattenero.brain.eval.EvalRunner
import dev.lattenero.brain.eval.EvalSuite
import dev.lattenero.brain.eval.EvalSuites
import dev.lattenero.brain.eval.ModelSpec
import dev.lattenero.brain.eval.PriceTable
import dev.lattenero.brain.eval.ShadowEval
import dev.lattenero.brain.eval.StoredRun
import dev.lattenero.brain.eval.UsageEval
import dev.lattenero.brain.eval.evalReview
import dev.lattenero.brain.http.readCorpusFile
import dev.lattenero.brain.memory.DedupReport
import dev.lattenero.brain.memory.DreamPass
import dev.lattenero.brain.memory.DreamReport
import dev.lattenero.brain.memory.EdgeBackfillReport
import dev.lattenero.brain.memory.Memory
import dev.lattenero.brain.memory.MemoryDedup
import dev.lattenero.brain.memory.MemorySaveRequest
import dev.lattenero.brain.memory.MemorySearchRequest
import dev.lattenero.brain.memory.MemorySearchResponse
import dev.lattenero.brain.memory.MemoryService
import dev.lattenero.brain.memory.MemoryStore
import dev.lattenero.brain.memory.MemoryStatus
import dev.lattenero.brain.memory.checkMemoryLimit
import dev.lattenero.brain.memory.QuarantineRow
import dev.lattenero.brain.memory.WorkerReport
import dev.lattenero.brain.memory.LegacyTranslation
import dev.lattenero.brain.memory.LORA_DEFAULT_TRIVIAL_MAX
import dev.lattenero.brain.memory.LoraExport
import dev.lattenero.brain.memory.datasetReport
import dev.lattenero.brain.rag.Corpus
import dev.lattenero.brain.rag.IndexReport
import dev.lattenero.brain.rag.RepoScanReport
import dev.lattenero.brain.rag.Repos
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import dev.lattenero.brain.rag.QueryRequest
import dev.lattenero.brain.rag.QueryResponse
import kap.Process
import kap.ProcessHandle
import kap.evalGraph
import kap.catchingResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Path
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val MAIN_LOGGER_NAME = "agent-brain"
private const val CLI_COMMAND_FAILED_LINE = "%s: %s"
private const val INDEX_FAIL_PREFIX = "index: "
private const val INDEX_REPOS_FAIL_PREFIX = "index-repos: "
private const val EVAL_FAIL_PREFIX = "eval: "
private const val HEALTH_UNREACHABLE_LINE = "health: %s unreachable (%s)"
private const val PROCESS_STOPPED_LINE = "process {} stopped: {}"

private val log = LoggerFactory.getLogger(MAIN_LOGGER_NAME)

const val EXIT_OK = 0
const val EXIT_FAIL = 1
const val EXIT_USAGE = 2

/** The supervised-loop start lines: one named value, never a literal at the call site. */
const val MEMORY_WORKER_LINE = "memory worker every {} ms with {}/{}"
const val CORRECTION_WORKER_LINE = "correction worker every {} ms with {}/{}"
const val PROCESS_EXHAUSTED_LINE = "process {} exhausted its restarts: {}"
const val VECTOR_PREVIEW = 5

/** The `corrections list` default row count. */
const val DEFAULT_LIST_LIMIT = 20

/** The owner's words bound in the `corrections list` face when no candidate exists yet. */
const val TEXT_PREVIEW_CAP = 80

const val USAGE = """usage: agent-brain <command> [args]

  serve              run the HTTP service + the bus tailer (applies pending migrations first)
  migrate [--status] apply pending migrations, or only report them
  ingest [--once]    tail the bus into Postgres without HTTP; --once drains and exits
  bus status         the tailer/ingest counters and the database count
  bridge [--once]    tail the bus file into the Kafka topic (bus_transport=kafka deployments)
  index [GLOB...] [--force] [--repo-prune]
                     index the corpus (globs from args, else ~/.zcode/agent-brain/corpus.txt);
                     --force re-embeds unchanged documents after an embedding-law change;
                     --repo-prune also skips test source sets, eval fixtures and worktrees
  index-repos [--dry-run] [--force] [--repo NAME]...
                     index the owner's repos under ~/Projects (kap, bot, zcode-bot-kotlin,
                     agent-brain); --dry-run scans and reports, no Postgres needed;
                     --force re-embeds unchanged documents
  query TEXT [--k N] [--iterate] [--hyde] [--rerank] [--relaxed]
                     hybrid retrieval with citations (no generation); --iterate runs the
                     agentic loop: decompose into sub-queries and fuse every leg;
                     --hyde adds a hypothetical-answer document leg
  memory search TEXT [--k N] | recent [--k N] [--kind K] | save KIND TEXT | quarantine | status | run [--once]
  memory quarantine-stats
                     quarantine reasons bucketed (template-echo / invalid-extraction / gave-up) —
                     the degraded-extractor placeholder rate
  memory dedup [--dry-run]
                     merge existing near-duplicate memories into their oldest row (one-shot, idempotent)
  backfill-edges     compute memory_edges over existing rows (one-shot, idempotent)
  dream [--limit N] [--dry-run]
                     judge clusters of COOLING near-neighbor memories pairwise and apply the verdicts
                     (supersede invalidates the old claim, same merges, distinct nothing); --dry-run
                     prints the plan and writes nothing
  export-lora-pairs [--limit N] [--out DIR]
                     write the LoRA SFT dataset: positives from processed turns (transcript ->
                     canonical extraction) + negatives from quarantine (raw -> empty); chat-format
                     JSONL under evals/lora/
  health [--url U]   GET /ready of a running service; exit 1 when degraded
  embed TEXT...      embed text(s) with the configured provider
  config             print the effective configuration (secrets redacted)
  rank-train --out MODEL.json REPORT.json...
                     train the pairwise listwise ranker from spent eval reports only
  eval [--suite NAME|PATH[,...]] [--gate G] [--matrix MODEL[@DIM],...] [--out DIR] [--strict]
       [--rerank] [--kernel] [--relaxed]
                     suites: recall-core (the default gate: 33 questions, gate 0.9),
                     extraction-core, grounded-citation, or a path to a suite file;
                     --matrix runs the same suites on >=2 models into one comparative artifact;
                     --rerank enables the listwise second stage; --kernel disables every
                     probabilistic chat stage for deterministic-core measurement;
                     --relaxed arms the production-depth pass with the OR-lexeme leg
                     (candidate depth always has it)
  eval latest [--suite S] [--matrix] [--limit N] [--md]
                     the last persisted run(s) from eval_runs (also GET /eval/latest)
  usage-eval [--sample N]
                     grade the production rag_query log with the judge: hit-rate and the graded
                     retrieval columns over REAL queries (the report rides the ledger as suite
                     "usage"); nothing to grade answers honestly and exits 0
  doctor [--days N] [--limit K]
                     the corpus doctor: judge-classify the graded failures of the production
                     rag_query log (corpus_gap / phrasing_mismatch / stale_chunk / unanswerable /
                     law_gap) into repair proposals; READ-ONLY (proposes, never writes); nothing
                     graded in the window answers honestly and exits 0
  shadow-eval [--limit N]
                     judge the newest completed bot turns past the cursor on the rubric: the
                     daily quality number for the REPLIES (ledger suite "shadow"); nothing new
                     answers honestly and exits 0
  translate-legacy [--max-items N] [--batch K] [--dry-run]
                     the English-corpus migration: legacy Spanish memories translate to English
                     in place (backup table first, re-embedded with nomic, stamped translated_at);
                     one judge call per batch
  corrections list [--limit N] | accept ID | reject ID
                     the owner's corrections (U8): review recent rows (id, status, kind, the rule
                     candidate or the first 80 chars of the owner's words) and decide — accept/
                     reject flips the status from pending|proposed; acceptance NEVER writes a KB,
                     hook or corpus file, it only stamps the row
"""

fun main(args: Array<String>) {
    exitProcess(runBlocking { run(args) })
}

@Suppress("TooGenericExceptionCaught", "CyclomaticComplexMethod") // CLI boundary: dispatch + classifyCommandFailure
suspend fun run(args: Array<String>): Int {
    val command = args.firstOrNull() ?: return usage()
    val rest = args.drop(1)
    return catchingResult {
        when (command) {
            "serve" -> serve()
            "migrate" -> migrate(status = "--status" in rest)
            "ingest" -> ingest(once = "--once" in rest)
            "bus" -> if (rest.firstOrNull() == "status") busStatus() else usage()
            "bridge" -> bridge(once = "--once" in rest)
            "query" -> query(rest)
            "index" -> index(rest)
            "index-repos" -> indexRepos(rest)
            "memory" -> memory(rest)
            "backfill-edges" -> backfillEdges()
            "dream" -> dream(rest)
            "export-lora-pairs" -> exportLoraPairs(rest)
            "eval" -> if (rest.firstOrNull() == "review") evalReview(rest.drop(1)) else eval(rest)
            "usage-eval" -> usageEval(rest)
            "doctor" -> doctor(rest)
            "shadow-eval" -> shadowEval(rest)
            "translate-legacy" -> translateLegacy(rest)
            "corrections" -> corrections(rest)
            "health" -> health(url = rest.optionValue("--url"))
            "embed" -> embed(rest)
            "config" -> printJson(Config.load().snapshot()).let { EXIT_OK }
            "rank-train" -> rankTrain(rest)
            else -> usage()
        }
    }.fold(
        onSuccess = { it },
        onFailure = { error ->
            classifyCommandFailure(error).fold(
                domain = { failure ->
                    fail(CLI_COMMAND_FAILED_LINE.format(Locale.ROOT, failure.area.label, failure.cause.message))
                },
                unexpected = { failure -> throw failure.cause },
            )
        },
    )
}

/**
 * One command, one Brain: the Resource graph releases the pool, the clients
 * and the providers on success, on failure and on cancellation.
 */
private suspend fun <T> withBrain(config: Config, block: suspend (Brain) -> T): T =
    Brain.resource(config).use(block)

private suspend fun serve(): Int {
    val config = Config.load()
    withBrain(config) { brain ->
        val applied = brain.migrator.apply()
        if (applied.isNotEmpty()) log.info("migrations applied: ${applied.joinToString()}")
        // The ONE process scope: every long-lived loop is a child of this scope,
        // so leaving it stops and joins them all (structured concurrency). A
        // process that exhausts its restarts is logged, never fatal for serve.
        withContext(Dispatchers.Default) {
            supervisorScope {
                val busProcess = startProcess(brain.bus.process())
                if (brain.bus.transport.kafkaConsumer != null) {
                    log.info(
                        "bus consumer on {} topic {} group {}",
                        config.kafkaBootstrap, config.kafkaTopic, config.kafkaGroup,
                    )
                } else {
                    log.info("bus tailer on {} every {} ms", config.busFile, config.busPollMs)
                }
                val memoryProcess = if (config.memoryWorker) {
                    startProcess(brain.memoryWorker.process(config.memoryPollMs.milliseconds)).also {
                        log.info(MEMORY_WORKER_LINE, config.memoryPollMs, brain.chat.name, brain.chat.model)
                    }
                } else {
                    null
                }
                // The corrections loop (plan U8) rides the same cadence
                // knob and the same chat provider as the memory worker.
                val correctionProcess = if (config.memoryWorker) {
                    startProcess(brain.correctionWorker.process(config.memoryPollMs.milliseconds)).also {
                        log.info(CORRECTION_WORKER_LINE, config.memoryPollMs, brain.chat.name, brain.chat.model)
                    }
                } else {
                    null
                }
                BrainServer.resource(
                    config, brain.readiness, brain.bus, brain.rag, brain.indexer, brain.memory,
                    busProcess = busProcess,
                    workers = listOfNotNull(busProcess, memoryProcess, correctionProcess),
                    evalLedger = brain.evalLedger,
                    metricsRegistry = brain.metricsRegistry, ragQueryLogger = brain.ragQueryLog,
                    answer = brain.answer,
                    embedReadStats = { brain.readEmbeddings.stats() },
                ).use {
                    holdUntilCancelled()
                }
            }
        }
    }
    return EXIT_OK
}

/**
 * Parks `serve` while its Resource block is open. The continuation is
 * intentionally never resumed: cancellation is the only exit, and the
 * enclosing `use` then releases the HTTP engine and every Brain component.
 */
private suspend fun holdUntilCancelled() {
    suspendCancellableCoroutine<Unit> { }
}

/**
 * Starts [process] as a child of this scope and logs its terminal outcome. The
 * returned handle is the process's observability surface (restarts, heartbeat
 * age). A process stopped on purpose is a sibling, not a parent; a process that
 * EXHAUSTED its restarts is a half-dead brain, so it escalates to a clean JVM
 * exit and launchd's KeepAlive revives every loop instead of running degraded.
 */
private fun CoroutineScope.startProcess(process: Process<*>): ProcessHandle<*> {
    val handle = process.startIn(this)
    launch {
        catchingResult { handle.await() }.exceptionOrNull()?.let { error ->
            classifyProcessFailure(error).fold(
                exhausted = { e ->
                    log.error(PROCESS_EXHAUSTED_LINE, handle.name, e.cause.message)
                    exitProcess(EXIT_FAIL)
                },
                stopped = { e ->
                    log.info(PROCESS_STOPPED_LINE, handle.name, e.cause.message)
                },
                unexpected = { e -> throw e.cause },
            )
        }
    }
    return handle
}

private suspend fun ingest(once: Boolean): Int {
    val config = Config.load()
    return withBrain(config) { brain ->
        brain.migrator.apply()
        if (once) {
            val handed = brain.bus.drain()
            val status = brain.bus.status()
            printJson(responseJson.encodeToJsonElement(BusStatus.serializer(), status))
            log.info("drained $handed event(s)")
        } else {
            brain.bus.run()
        }
        EXIT_OK
    }
}

private suspend fun index(args: List<String>): Int {
    val config = Config.load()
    val force = "--force" in args
    val repoPrune = "--repo-prune" in args
    val globs = args.filterNot { it == "--force" || it == "--repo-prune" }.ifEmpty { readCorpusFile(config) }
    if (globs.isEmpty()) return fail("index: no globs given and ${config.corpusFile} is empty or missing")
    return withBrain(config) { brain ->
        brain.migrator.apply()
        val report = catchingResult {
            brain.indexer.indexGlobs(
                globs,
                force,
                extraPrunedPathParts = if (repoPrune) Corpus.REPO_PRUNED_PATH_PARTS else emptyList(),
            )
        }.fold(
            onSuccess = { it },
            onFailure = { e -> return@withBrain fail(INDEX_FAIL_PREFIX + e.message) },
        )
        printJson(responseJson.encodeToJsonElement(IndexReport.serializer(), report))
        if (report.failed.isEmpty()) EXIT_OK else EXIT_FAIL
    }
}

private data class RepoArgs(val dryRun: Boolean = false, val force: Boolean = false, val names: List<String>)

/** The parser's state is a value: a fold, not mutable flags. */
private data class RepoState(
    val dryRun: Boolean = false,
    val force: Boolean = false,
    val names: List<String> = emptyList(),
    val repoPending: Boolean = false,
    val error: Boolean = false,
)

private fun parseRepoArgs(args: List<String>): RepoArgs? {
    val state = args.fold(RepoState()) { current, arg ->
        when {
            current.error -> current
            current.repoPending -> current.copy(names = current.names + arg, repoPending = false)
            arg == "--dry-run" -> current.copy(dryRun = true)
            arg == "--force" -> current.copy(force = true)
            arg == "--repo" -> current.copy(repoPending = true)
            else -> current.copy(error = true)
        }
    }
    if (state.error || state.repoPending) return null
    return RepoArgs(state.dryRun, state.force, state.names.ifEmpty { Repos.DEFAULT_NAMES })
}

/** `index-repos`: one glob per repository, the same Corpus/Chunker/RagStore/Indexer path as `index`. */
internal suspend fun indexRepos(args: List<String>, repos: Repos = Repos()): Int {
    val request = parseRepoArgs(args)
        ?: return fail("index-repos: usage: index-repos [--dry-run] [--force] [--repo NAME]...")
    return runRepoIndex(request, repos)
}

private suspend fun runRepoIndex(request: RepoArgs, repos: Repos): Int =
    catchingResult { repos.plan(request.names) }.fold(
        onSuccess = { plan ->
            if (request.dryRun) {
                printJson(responseJson.encodeToJsonElement(RepoScanReport.serializer(), plan.report))
                EXIT_OK
            } else {
                indexPlan(plan, request.force)
            }
        },
        onFailure = { e -> fail(INDEX_REPOS_FAIL_PREFIX + e.message) },
    )

private suspend fun indexPlan(plan: Repos.Plan, force: Boolean): Int {
    if (plan.repositories.none { it.present }) {
        return fail("index-repos: no repository roots found under ${plan.report.projectsDir}")
    }
    val config = Config.load()
    return withBrain(config) { brain ->
        brain.migrator.apply()
        val report = brain.indexer.index(plan.scan.documents, plan.scan.skipped, plan.pruneKept, force)
        printJson(responseJson.encodeToJsonElement(IndexReport.serializer(), report))
        if (report.failed.isEmpty()) EXIT_OK else EXIT_FAIL
    }
}

/** The eval's chat-policy switches, parsed once and passed as one value. */
private data class EvalFlags(
    val rerank: Boolean = false,
    val chatFree: Boolean = false,
    val hyde: Boolean = false,
    val relaxed: Boolean = false,
)

/** The parsed invocation shared by the single run and the matrix: one place for flags and defaults. */
private class EvalInvocation(
    val suites: List<EvalSuite>,
    val gate: Double?,
    val prices: PriceTable,
    val config: Config,
    val outDir: java.nio.file.Path,
    val flags: EvalFlags = EvalFlags(),
)

/**
 * `eval [--suite ...] [--gate G] [--matrix a,b] [--out DIR] [--strict]`.
 *
 * The default is the cheap CI gate: the shipped recall suite at its declared
 * gate. `--matrix` compares >= 2 models on the same suites and produces ONE
 * artifact — the table plus the recommendation per turn — and reports instead
 * of gating (a model below the gate is a finding, not a broken build), unless
 * `--strict` is asked for.
 */
private suspend fun eval(args: List<String>): Int {
    if (args.firstOrNull() == "latest") return evalLatest(args.drop(1))
    return catchingResult { parseEvalInvocation(args) }.fold(
        onSuccess = { invocation ->
            val matrixSpec = args.optionValue("--matrix")
            if (matrixSpec == null) evalSuite(invocation) else evalMatrix(invocation, matrixSpec, "--strict" in args)
        },
        onFailure = { e -> fail("eval: ${e.message ?: e.toString()}") },
    )
}

private fun parseEvalInvocation(args: List<String>): EvalInvocation {
    val specs = args.optionValue("--suite")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        ?: listOf(EvalSuite.DEFAULT)
    val outDir = java.nio.file.Path.of(args.optionValue("--out") ?: "evals/artifacts")
    java.nio.file.Files.createDirectories(outDir)
    return EvalInvocation(
        suites = specs.map { EvalSuites.load(it) },
        gate = args.optionValue("--gate")?.toDoubleOrNull(),
        prices = PriceTable.load(),
        config = Config.load(),
        outDir = outDir,
        flags = EvalFlags(
            rerank = "--rerank" in args,
            chatFree = "--kernel" in args,
            hyde = "--hyde" in args,
            relaxed = "--relaxed" in args,
        ),
    )
}

private suspend fun evalSuite(invocation: EvalInvocation): Int {
    val suite = invocation.suites.singleOrNull()
        ?: return fail("eval: several suites need --matrix (or run them one at a time)")
    val gate = invocation.gate ?: suite.gate
    val report = EvalRunner(
        invocation.config,
        suite,
        EvalOptions(
            gate = gate,
            prices = invocation.prices,
            rerank = invocation.flags.rerank,
            rerankStage = if (invocation.flags.rerank) invocation.config.ragRerankStage else null,
            hyde = invocation.flags.hyde,
            chatFree = invocation.flags.chatFree,
            relaxed = invocation.flags.relaxed,
        ),
    ).run()
    val name = "eval-${stamp(report.startedAt)}"
    val markdown = EvalRunner.markdown(report)
    val json = responseJson.encodeToString(EvalReport.serializer(), report)
    writeArtifact(invocation.outDir, name, markdown, json)
    writeArtifact(invocation.outDir, "latest", markdown, json)
    printJson(responseJson.encodeToJsonElement(EvalReport.serializer(), report))
    val gates = listOf(
        report.ok,
        report.answerOk != false,
        report.evidenceOk != false,
        report.candidateOk != false,
    )
    return if (gates.all { it }) EXIT_OK else EXIT_FAIL
}

private suspend fun evalMatrix(invocation: EvalInvocation, matrixSpec: String, strict: Boolean): Int {
    val report = catchingResult {
        val models = ModelSpec.parseList(matrixSpec)
        val suites = if (invocation.gate == null) {
            invocation.suites
        } else {
            invocation.suites.map { it.copy(gate = invocation.gate) }
        }
        EvalMatrixRunner(invocation.config, suites, models, invocation.prices).run()
    }.getOrElse { e -> return fail(EVAL_FAIL_PREFIX + e.message) }
    val markdown = EvalMatrixMarkdown.render(report)
    val json = responseJson.encodeToString(EvalMatrixReport.serializer(), report)
    writeArtifact(invocation.outDir, "matrix-${stamp(report.startedAt)}", markdown, json)
    writeArtifact(invocation.outDir, "latest-matrix", markdown, json)
    printJson(responseJson.encodeToJsonElement(EvalMatrixReport.serializer(), report))
    return if (strict && report.rows.any { !it.ok }) EXIT_FAIL else EXIT_OK
}

/** `eval latest`: the ledger's own answer, so the bot reads a run instead of re-running one. */
private suspend fun evalLatest(args: List<String>): Int {
    val config = Config.load()
    val limit = args.optionValue("--limit")?.toIntOrNull() ?: EvalLedger.DEFAULT_LIMIT
    val runs = Database(config).use { db ->
        EvalLedger(db, config.embedDim).latest(
            suite = args.optionValue("--suite"),
            matrix = "--matrix" in args,
            limit = limit,
        )
    }
    return if (runs.isEmpty()) {
        fail("eval latest: no persisted runs")
    } else {
        if ("--md" in args) {
            print(EvalLedgerMarkdown.render(runs))
        } else {
            val json = responseJson.encodeToJsonElement(ListSerializer(StoredRun.serializer()), runs)
            printJson(json)
        }
        EXIT_OK
    }
}

/**
 * `usage-eval [--sample N]`: grade the production rag_query log with the
 * judge. Nothing to grade answers honestly and exits 0; a report below the
 * usage gate exits 1 (the nightly speaks LOUD on it). The report rides the
 * ledger and the artifacts like any suite run.
 */
private suspend fun usageEval(args: List<String>): Int {
    val sample = args.optionValue("--sample")?.toIntOrNull() ?: UsageEval.DEFAULT_SAMPLE
    if (sample < 1) return fail("usage-eval: --sample must be >= 1")
    return withBrain(Config.load()) { brain ->
        brain.migrator.apply()
        val ungraded = brain.usageEval.ungradedCount()
        if (ungraded == 0L) {
            printJson(buildUsageNothing(0))
            return@withBrain EXIT_OK
        }
        val report = brain.usageEval.grade(sampleSize = sample) ?: run {
            printJson(buildUsageNothing(ungraded))
            return@withBrain EXIT_OK
        }
        val json = responseJson.encodeToString(EvalReport.serializer(), report)
        val outDir = java.nio.file.Path.of("evals/artifacts")
        java.nio.file.Files.createDirectories(outDir)
        writeArtifact(outDir, "usage-${stamp(report.startedAt)}", EvalRunner.markdown(report), json)
        writeArtifact(outDir, "latest-usage", EvalRunner.markdown(report), json)
        printJson(responseJson.parseToJsonElement(json))
        if (report.ok) EXIT_OK else EXIT_FAIL
    }
}

private fun buildUsageNothing(ungraded: Long): JsonObject = buildJsonObject {
    put("suite", "usage")
    put("graded", 0)
    put("ungraded", ungraded)
}

/**
 * `doctor [--days N] [--limit K]`: the corpus doctor — the graded failures
 * of the production rag_query log, one judge call per failure, classified
 * into repair proposals. READ-ONLY by design: the doctor proposes (artifacts
 * + the summary the weekly script announces), it never writes the corpus.
 * Nothing graded in the window answers honestly and exits 0; a run WITH
 * failures is a FINDING, not a broken run — the exit stays 0 and the failure
 * rate speaks in the report.
 */
private suspend fun doctor(args: List<String>): Int {
    val days = args.optionValue("--days")?.toIntOrNull() ?: CorpusDoctor.DEFAULT_DAYS
    val limit = args.optionValue("--limit")?.toIntOrNull() ?: CorpusDoctor.DEFAULT_LIMIT
    val invalid = listOf(
        "days" to (days < 1),
        "limit" to (limit < 1),
    ).filter { it.second }
    if (invalid.isNotEmpty()) {
        return fail("doctor: invalid " + invalid.joinToString(", ") { (name, _) -> name })
    }
    return withBrain(Config.load()) { brain ->
        brain.migrator.apply()
        val report = brain.corpusDoctor.diagnose(days = days, limit = limit) ?: run {
            printJson(buildJsonObject {
                put("doctor", "corpus-doctor")
                put("window_days", days)
                put("graded", 0)
                put("failed", 0)
            })
            return@withBrain EXIT_OK
        }
        val markdown = report.markdown()
        val json = responseJson.encodeToString(CorpusDoctor.DoctorReport.serializer(), report)
        val outDir = java.nio.file.Path.of("evals/artifacts")
        java.nio.file.Files.createDirectories(outDir)
        writeArtifact(outDir, "doctor-${stamp(report.startedAt)}", markdown, json)
        writeArtifact(outDir, "latest-doctor", markdown, json)
        printJson(responseJson.parseToJsonElement(json))
        EXIT_OK
    }
}

/**
 * `shadow-eval [--limit N]`: judge the newest completed bot turns past the
 * cursor state file on the rubric. Nothing new answers honestly and exits 0;
 * a run below the shadow gate exits 1 (the nightly speaks LOUD on it). The
 * report rides the ledger as suite "shadow" and the artifacts.
 */
private suspend fun shadowEval(args: List<String>): Int {
    val limit = args.optionValue("--limit")?.toIntOrNull() ?: ShadowEval.DEFAULT_LIMIT
    if (limit < 1) return fail("shadow-eval: --limit must be >= 1")
    return withBrain(Config.load()) { brain ->
        brain.migrator.apply()
        val report = brain.shadowEval.grade(limit = limit) ?: run {
            printJson(buildJsonObject {
                put("suite", "shadow")
                put("graded", 0)
            })
            return@withBrain EXIT_OK
        }
        val json = responseJson.encodeToString(EvalReport.serializer(), report)
        val outDir = java.nio.file.Path.of("evals/artifacts")
        java.nio.file.Files.createDirectories(outDir)
        writeArtifact(outDir, "shadow-${stamp(report.startedAt)}", EvalRunner.markdown(report), json)
        writeArtifact(outDir, "latest-shadow", EvalRunner.markdown(report), json)
        printJson(responseJson.parseToJsonElement(json))
        if (report.ok) EXIT_OK else EXIT_FAIL
    }
}

/**
 * `translate-legacy [--max-items N] [--batch K] [--dry-run]`: the English-
 * corpus migration — the legacy Spanish memories translate to English in
 * place (one judge call per batch), re-embedded with nomic, stamped
 * translated_at. A backup table snapshots the originals; the marker makes an
 * at-least-once replay a no-op. Exit 0 while any batch succeeded; 1 when
 * every batch failed (the nightly speaks LOUD).
 */
private suspend fun translateLegacy(args: List<String>): Int {
    val maxItems = args.optionValue("--max-items")?.toIntOrNull() ?: LegacyTranslation.DEFAULT_MAX_ITEMS
    val batch = args.optionValue("--batch")?.toIntOrNull() ?: LegacyTranslation.DEFAULT_BATCH
    val dryRun = "--dry-run" in args
    val invalid = listOf(
        "max-items" to (maxItems < 1),
        "batch" to (batch !in 1..LegacyTranslation.MAX_BATCH),
    ).filter { it.second }
    if (invalid.isNotEmpty()) {
        return fail("translate-legacy: invalid " + invalid.joinToString(", ") { (name, _) -> name })
    }
    return withBrain(Config.load()) { brain ->
        brain.migrator.apply()
        val report = brain.legacyTranslation.run(maxItems = maxItems, batchSize = batch, dryRun = dryRun)
        printJson(buildJsonObject {
            put("batches", report.batches)
            put("translated", report.translated)
            put("failedBatches", report.failedBatches)
            put("failedItems", report.failedItems)
            put("backupTable", report.backupTable)
            put("dryRun", dryRun)
        })
        if (report.failedBatches == report.batches && report.batches > 0) EXIT_FAIL else EXIT_OK
    }
}

/** One artifact, two faces: the markdown a human reads and the JSON a machine reads. */
private fun writeArtifact(dir: java.nio.file.Path, name: String, markdown: String, json: String) {
    java.nio.file.Files.writeString(dir.resolve("$name.md"), markdown)
    java.nio.file.Files.writeString(dir.resolve("$name.json"), json)
}

private fun stamp(startedAt: String): String = startedAt.replace(":", "").replace("+", "_")

/**
 * A model-free read needs the store, not the model graph. The old path built
 * the whole Brain (embedder + chat clients) before the query, so `memory
 * recent` failed with "embed: opencode API key is not set" whenever the caller
 * (the SessionStart hook) had no key in its environment. `eval latest` already
 * reads the database this way; these commands join it.
 */
private suspend fun <T> withMemoryStore(config: Config, block: suspend (MemoryStore) -> T): T =
    Database(config).use { db -> block(MemoryStore(db)) }

/** `memory recent`: store-only, serialized exactly as the service path. */
internal suspend fun memoryRecent(config: Config, rest: List<String>): Int {
    val limit = rest.optionValue("--k")?.toIntOrNull() ?: MemoryService.DEFAULT_K
    checkMemoryLimit(limit)
    val kind = rest.optionValue("--kind")?.let(MemoryKind::parse)
    val rows = withMemoryStore(config) { store -> store.recent(limit, kind?.wire) }
    printJson(responseJson.encodeToJsonElement(ListSerializer(Memory.serializer()), rows))
    return EXIT_OK
}

/** `memory quarantine`: the same store-only read. */
internal suspend fun memoryQuarantine(config: Config, rest: List<String>): Int {
    val limit = rest.optionValue("--k")?.toIntOrNull() ?: MemoryService.DEFAULT_K
    val rows = withMemoryStore(config) { store -> store.quarantined(limit.coerceIn(1, MemoryService.MAX_K)) }
    printJson(responseJson.encodeToJsonElement(ListSerializer(QuarantineRow.serializer()), rows))
    return EXIT_OK
}

private suspend fun memory(args: List<String>): Int {
    val sub = args.firstOrNull() ?: return usage()
    val rest = args.drop(1)
    val config = Config.load()
    return when (sub) {
        "recent" -> memoryRecent(config, rest)
        "quarantine" -> memoryQuarantine(config, rest)
        else -> withBrain(config) { brain ->
            when (sub) {
                "search" -> {
                    val k = rest.optionValue("--k")?.toIntOrNull() ?: MemorySearchRequest(query = "").k
                    val text = rest.withoutOption("--k").joinToString(" ")
                    if (text.isBlank()) {
                        usage()
                    } else {
                        val response = brain.memory.search(MemorySearchRequest(text, k))
                        printJson(responseJson.encodeToJsonElement(MemorySearchResponse.serializer(), response))
                        EXIT_OK
                    }
                }
                "save" -> {
                    val wire = rest.firstOrNull()
                    if (wire == null) {
                        usage()
                    } else {
                        val kind = MemoryKind.parse(wire)
                        val saved = brain.memory.save(MemorySaveRequest(kind, rest.drop(1).joinToString(" ")))
                        printJson(responseJson.encodeToJsonElement(Memory.serializer(), saved))
                        EXIT_OK
                    }
                }
                "quarantine-stats" -> memoryQuarantineStats(brain)
                "dedup" -> memoryDedup(brain, dryRun = "--dry-run" in rest)
                "status" -> {
                    printJson(responseJson.encodeToJsonElement(MemoryStatus.serializer(), brain.memory.status()))
                    EXIT_OK
                }
                "run" -> {
                    brain.migrator.apply()
                    if ("--once" in rest) {
                        val report = brain.memoryWorker.processOnce()
                        printJson(responseJson.encodeToJsonElement(WorkerReport.serializer(), report))
                    } else {
                        brain.memoryWorker.run(config.memoryPollMs.milliseconds)
                    }
                    EXIT_OK
                }
                else -> usage()
            }
        }
    }
}

private fun List<String>.withoutOption(flag: String): List<String> =
    filterIndexed { i, a -> a != flag && (i == 0 || this[i - 1] != flag) }

/** Quarantine reasons, bucketed — the degraded-extractor placeholder rate. */
private suspend fun memoryQuarantineStats(brain: Brain): Int {
    val reasons = brain.memoryStore.quarantineReasons()
    printJson(responseJson.encodeToJsonElement(
        MapSerializer(String.serializer(), Long.serializer()),
        reasons,
    ))
    return EXIT_OK
}

/**
 * `dream [--limit N] [--dry-run]`: the one-shot dream pass over COOLING
 * near-neighbor clusters — the SAME verdict machinery the worker's reconcile
 * rides, applied pairwise within each cluster. Never wired to a worker
 * cadence: dreaming runs when the operator calls it.
 */
private suspend fun dream(args: List<String>): Int {
    val limit = args.optionValue("--limit")?.toIntOrNull() ?: DreamPass.DEFAULT_LIMIT
    if (limit !in 1..DreamPass.MAX_LIMIT) return fail("dream: limit must be between 1 and ${DreamPass.MAX_LIMIT}")
    val dryRun = "--dry-run" in args
    val config = Config.load()
    return withBrain(config) { brain ->
        brain.migrator.apply()
        val report = DreamPass(brain.memoryStore, brain.verdictJudge).run(config.memoryHalfLifeDays, limit, dryRun)
        printJson(responseJson.encodeToJsonElement(DreamReport.serializer(), report))
        EXIT_OK
    }
}

/**
 * `export-lora-pairs [--limit N] [--trivial-max N] [--out DIR]`: the LoRA
 * dataset builder — positives from processed turns (transcript -> canonical
 * extraction), negatives from quarantine (raw degenerate answer -> empty
 * extraction) and TRIVIALS from short zero-memory turns (the empty discipline
 * the run-400 gate said the model was missing), chat-format JSONL. The
 * closing project's first brick: the training pairs live in the bus; the gate
 * is the eval matrix.
 */
private suspend fun exportLoraPairs(args: List<String>): Int {
    val limit = args.optionValue("--limit")?.toIntOrNull() ?: 5_000
    val trivialMax = args.optionValue("--trivial-max")?.toIntOrNull() ?: LORA_DEFAULT_TRIVIAL_MAX
    val invalid = listOf(
        "limit" to (limit < 1),
        "trivial-max" to (trivialMax < 0),
    ).filter { it.second }
    if (invalid.isNotEmpty()) {
        return fail("export-lora-pairs: invalid " + invalid.joinToString(", ") { (name, _) -> name })
    }
    val out = args.optionValue("--out") ?: "evals/lora"
    val config = Config.load()
    return withBrain(config) { brain ->
        brain.migrator.apply()
        val dataset = LoraExport(brain.memoryStore).export(Path.of(out), limit, trivialMax)
        println(datasetReport(dataset))
        EXIT_OK
    }
}

/**
 * `memory dedup [--dry-run]`: the one-shot backfill. Plan from values, apply
 * unless --dry-run; idempotent — a second run plans nothing to merge.
 */
private suspend fun memoryDedup(brain: Brain, dryRun: Boolean): Int {
    val rows = brain.memoryStore.dedupRows()
    val plan = MemoryDedup.plan(rows)
    if (!dryRun) brain.memoryStore.applyDedup(plan)
    printJson(responseJson.encodeToJsonElement(DedupReport.serializer(), MemoryDedup.report(rows, plan, dryRun)))
    return EXIT_OK
}

/**
 * `corrections list [--limit N] | accept ID | reject ID` (plan U8): the
 * owner's review surface. list prints the recent rows (id, status, kind, and
 * the rule candidate or the first 80 chars of the owner's words); accept and
 * reject flip the row's status with decided_at — only from pending |
 * proposed, so decided rows and machine-closed no-rule rows stay closed.
 * NOTHING writes to KBs, hooks or the corpus: acceptance is a status flip,
 * the proposal stays in the row. An unknown id answers one honest line and exits 1.
 */
private suspend fun corrections(args: List<String>): Int {
    val sub = args.firstOrNull() ?: return usage()
    return when (sub) {
        "list" -> correctionsList(limit = args.optionValue("--limit")?.toIntOrNull() ?: DEFAULT_LIST_LIMIT)
        "accept" -> correctionsDecide(CorrectionStatus.ACCEPTED, sub, args.drop(1))
        "reject" -> correctionsDecide(CorrectionStatus.REJECTED, sub, args.drop(1))
        else -> usage()
    }
}

private suspend fun correctionsList(limit: Int): Int {
    if (limit < 1) return fail("corrections: --limit must be >= 1")
    return withBrain(Config.load()) { brain ->
        brain.migrator.apply()
        val rows = brain.correctionStore.listRecent(limit)
        printJson(buildJsonArray {
            rows.forEach { row ->
                add(buildJsonObject {
                    put("id", row.id)
                    put("status", row.status)
                    put("kind", row.kind)
                    put("candidate", row.candidate)
                    put("text_preview", row.text.take(TEXT_PREVIEW_CAP))
                })
            }
        })
        EXIT_OK
    }
}

private const val CORRECTION_CANNOT_DECIDE = "corrections: id unknown or closed (accepted, rejected, no-rule)"

private suspend fun correctionsDecide(status: CorrectionStatus, sub: String, args: List<String>): Int {
    val id = args.firstOrNull() ?: return fail("corrections: usage: corrections $sub ID")
    return withBrain(Config.load()) { brain ->
        brain.migrator.apply()
        val flipped = brain.correctionStore.decide(id, status, OffsetDateTime.now())
        if (!flipped) {
            return@withBrain fail(CORRECTION_CANNOT_DECIDE)
        }
        val row = brain.correctionStore.byId(id)
        printJson(buildJsonObject {
            put("id", id)
            put("status", status.wire)
            put("candidate", row?.candidate)
        })
        EXIT_OK
    }
}

/**
 * `backfill-edges` (B4): compute memory_edges over the EXISTING rows — the
 * related band per batch, the turn cliques and the temporal chains as set
 * statements. Idempotent: a second run lands nothing new.
 */
private suspend fun backfillEdges(): Int {
    val config = Config.load()
    return withBrain(config) { brain ->
        brain.migrator.apply()
        val report = brain.edgeBackfill.backfill(config.memoryHalfLifeDays)
        printJson(responseJson.encodeToJsonElement(EdgeBackfillReport.serializer(), report))
        EXIT_OK
    }
}

private suspend fun query(args: List<String>): Int {
    val k = args.optionValue("--k")?.toIntOrNull() ?: QueryRequest(query = "").k
    val text = args.withoutOption("--k").withoutOption("--iterate").withoutOption("--hyde")
        .withoutOption("--rerank").withoutOption("--relaxed").joinToString(" ")
    if (text.isBlank()) return usage()
    val config = Config.load()
    return withBrain(config) { brain ->
        val response = brain.rag.query(
            QueryRequest(
                text,
                k,
                rerank = "--rerank" in args,
                iterate = "--iterate" in args,
                hyde = "--hyde" in args,
                relaxed = "--relaxed" in args,
            ),
        )
        printJson(responseJson.encodeToJsonElement(QueryResponse.serializer(), response))
        EXIT_OK
    }
}

private suspend fun bridge(once: Boolean): Int {
    val config = Config.load()
    KafkaTopics.ensure(config)
    return KafkaBridge.of(config).evalGraph().use { bridge ->
        if (once) {
            val produced = bridge.drain()
            printJson(buildJsonObject { put("produced", produced); put("offset", bridge.tailer.offset); put("topic", config.kafkaTopic) })
        } else {
            bridge.run(Duration.parse("${config.busPollMs}ms"))
        }
        EXIT_OK
    }
}

private suspend fun busStatus(): Int {
    val config = Config.load()
    return withBrain(config) { brain ->
        val status = brain.bus.status()
        printJson(responseJson.encodeToJsonElement(BusStatus.serializer(), status))
        EXIT_OK
    }
}

private suspend fun migrate(status: Boolean): Int {
    val config = Config.load()
    return withBrain(config) { brain ->
        val appliedNow = if (status) emptyList() else brain.migrator.apply()
        val state = brain.migrator.status()
        printJson(
            buildJsonObject {
                putJsonArray("applied_now") { appliedNow.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("applied") { state.applied.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("pending") { state.pending.forEach { add(JsonPrimitive(it)) } }
                put("embed_dim", state.embedDim)
            },
        )
        if (state.pending.isEmpty()) EXIT_OK else EXIT_FAIL
    }
}

private suspend fun health(url: String?): Int {
    val config = Config.load()
    val target = url ?: "http://${config.httpHost}:${config.httpPort}/ready"
    return withBrain(config) { brain ->
        catchingResult {
            val response = brain.httpClient.get(target)
            val body = response.bodyAsText()
            println(body)
            val parsed = catchingResult { HttpClients.json.decodeFromString<ReadyResponse>(body) }
            if (response.status.value == 200 && parsed.getOrNull()?.ok == true) EXIT_OK else EXIT_FAIL
        }.fold(
            onSuccess = { it },
            onFailure = { e ->
                fail(HEALTH_UNREACHABLE_LINE.format(Locale.ROOT, target, e.message))
            },
        )
    }
}

private suspend fun embed(texts: List<String>): Int {
    if (texts.isEmpty()) return usage()
    val config = Config.load()
    return withBrain(config) { brain ->
        val vectors = brain.provider.embed(texts)
        printJson(
            buildJsonObject {
                put("provider", brain.provider.name)
                put("model", brain.provider.model)
                put("vectors", previews(texts, vectors))
            },
        )
        EXIT_OK
    }
}

private fun previews(texts: List<String>, vectors: List<FloatArray>): JsonArray = buildJsonArray {
    texts.zip(vectors).forEach { (text, vector) ->
        add(
            buildJsonObject {
                put("text", text)
                put("dim", vector.size)
                putJsonArray("head") { vector.take(VECTOR_PREVIEW).forEach { add(JsonPrimitive(it)) } }
            },
        )
    }
}

private fun List<String>.optionValue(flag: String): String? {
    val index = indexOf(flag)
    return if (index >= 0 && index + 1 < size) this[index + 1] else null
}

private fun printJson(value: kotlinx.serialization.json.JsonElement) {
    println(responseJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), value))
}

private fun usage(): Int {
    System.err.print(USAGE)
    return EXIT_USAGE
}

private fun fail(message: String): Int {
    System.err.println("agent-brain: $message")
    return EXIT_FAIL
}
