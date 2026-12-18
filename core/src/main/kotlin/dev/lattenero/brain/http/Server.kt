package dev.lattenero.brain.http

import dev.lattenero.brain.VERSION
import dev.lattenero.brain.bus.BusPipeline
import dev.lattenero.brain.bus.TurnCosts
import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import dev.lattenero.brain.embeddings.EmbedReadMetrics
import dev.lattenero.brain.embeddings.EmbeddingProvider
import dev.lattenero.brain.embeddings.ProviderHealth
import dev.lattenero.brain.eval.EvalLedger
import dev.lattenero.brain.eval.StoredRun
import dev.lattenero.brain.memory.MemoryKind
import dev.lattenero.brain.memory.MemorySaveRequest
import dev.lattenero.brain.memory.MemorySearchRequest
import dev.lattenero.brain.memory.MemoryService
import dev.lattenero.brain.rag.AnswerAttempt
import dev.lattenero.brain.rag.AnswerRequest
import dev.lattenero.brain.rag.AnswerService
import dev.lattenero.brain.rag.IndexRequest
import dev.lattenero.brain.rag.Indexer
import dev.lattenero.brain.rag.QueryRequest
import dev.lattenero.brain.rag.QuerySource
import dev.lattenero.brain.rag.RagQueryLogger
import dev.lattenero.brain.rag.RagService
import org.slf4j.LoggerFactory
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.ktor.http.HttpStatusCode
import kap.Kap
import kap.KapTypeSafe
import kap.ProcessHandle
import kap.evalGraph
import kap.recover
import kotlin.time.TimeSource
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.http.ContentType
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.Locale

private const val BAD_QUERY_HINT = "bad query"
private const val BAD_REQUEST_HINT = "bad request"
private const val BODY_ERROR_LINE = "%s: %s"

private val log = LoggerFactory.getLogger("agent-brain")

@Serializable
data class DbCheck(
    val ok: Boolean,
    val applied: Int = 0,
    val pending: List<String> = emptyList(),
    val embedDim: Int? = null,
    val expectedEmbedDim: Int,
    val detail: String? = null,
)

@Serializable
@KapTypeSafe
data class Checks(val db: DbCheck, val embed: ProviderHealth)

@Serializable
data class ReadyResponse(val status: String, val version: String, val checks: Checks) {
    val ok: Boolean get() = status == STATUS_OK

    companion object {
        const val STATUS_OK = "ok"
        const val STATUS_DEGRADED = "degraded"
    }
}

/**
 * One supervised loop's live face for /health: its name, its restart count and
 * the age of its last heartbeat. A dead loop's age grows without bound — the
 * sentinel's signal — while a healthy one beats every [kap.HeartbeatInterval].
 */
@Serializable
data class WorkerHealth(val name: String, val restarts: Int, val heartbeatAgeMs: Long)

@Serializable
data class HealthResponse(
    val status: String,
    val version: String,
    val config: JsonObject,
    val workers: List<WorkerHealth> = emptyList(),
    val embedRead: EmbedReadMetrics? = null,
)

/**
 * /ready exercises every dependency for real: migrations applied, embed_dim
 * agreeing with the database, the provider actually embedding. A green
 * /ready on an empty stack is the P0 definition of done.
 */
class Readiness(
    private val config: Config,
    private val db: Database,
    private val migrator: Migrator,
    private val provider: EmbeddingProvider,
) {
    /** The two probes are independent, so the typed builder runs them in parallel. */
    suspend fun check(): ReadyResponse {
        val checks = kap(::Checks)
            .with { db from dbCheck() }
            .with { embed from provider.health() }
            .evalGraph()
        val ok = checks.db.ok && checks.embed.ok
        return ReadyResponse(
            status = if (ok) ReadyResponse.STATUS_OK else ReadyResponse.STATUS_DEGRADED,
            version = VERSION,
            checks = checks,
        )
    }

    private suspend fun dbCheck(): DbCheck =
        Kap {
            val state = migrator.status()
            val pingable = db.ping()
            val dimOk = state.embedDim == config.embedDim
            DbCheck(
                ok = pingable && state.pending.isEmpty() && dimOk,
                applied = state.applied.size,
                pending = state.pending,
                embedDim = state.embedDim,
                expectedEmbedDim = config.embedDim,
            )
        }
            .recover { error -> DbCheck(ok = false, expectedEmbedDim = config.embedDim, detail = error.toString()) }
            .evalGraph()
}

val responseJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

@Serializable
data class ErrorResponse(val error: String)

private data class ApiReply(val status: HttpStatusCode, val body: ErrorResponse)

/**
 * Receive and decode the request body, answering a decode failure with a 400
 * that names the expected shape ([hint]). Cancellation is not a decode
 * failure: the CE arm rethrows first, so a disconnected client never reads a
 * misleading 400 and the route's coroutine unwinds cleanly. [receive] and
 * [badRequest] are the effect edges, so the law is provable without an HTTP
 * engine.
 */
@Suppress("TooGenericExceptionCaught") // decode boundary: every non-cancellation failure is a bad body
internal suspend fun <T> receiveBodyOrBadRequest(
    hint: String,
    receive: suspend () -> T,
    badRequest: suspend (String) -> Unit,
): T? = try {
    receive()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    val reason: String = classifyApiError(error).fold(
        badRequest = { BODY_ERROR_LINE.format(Locale.ROOT, hint, it.reason) },
        unavailable = { BODY_ERROR_LINE.format(Locale.ROOT, hint, it.reason) },
        unexpected = { BODY_ERROR_LINE.format(Locale.ROOT, hint, it.cause.message) },
        fatal = { rethrowApiFailure(it.cause) },
    )
    badRequest(reason)
    null
}

/** The same law at the routes, one line per endpoint: decode, or answer the 400. */
private suspend inline fun <reified T> ApplicationCall.receiveBodyOrBadRequest(hint: String): T? =
    receiveBodyOrBadRequest(hint, { receive<T>() }, { respond(HttpStatusCode.BadRequest, ErrorResponse(it)) })

private suspend fun ApplicationCall.respondBadRequest(hint: String, reason: String?) {
    respond(HttpStatusCode.BadRequest, ErrorResponse(reason ?: hint))
}

/** Route failure classification: 400 for bad input, 503 for provider outage, rethrow for bugs. */
@Suppress("TooGenericExceptionCaught") // route boundary: classify every failure once
private suspend fun ApplicationCall.runApiOrBadRequest(hint: String, block: suspend () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        val reply: ApiReply = classifyApiError(error).fold(
            badRequest = { ApiReply(HttpStatusCode.BadRequest, ErrorResponse(it.reason ?: hint)) },
            unavailable = { ApiReply(HttpStatusCode.ServiceUnavailable, ErrorResponse(it.reason ?: hint)) },
            unexpected = { rethrowApiFailure(it.cause) },
            fatal = { rethrowApiFailure(it.cause) },
        )
        respond(reply.status, reply.body)
    }
}

private suspend fun ApplicationCall.runRagOrBadRequest(block: suspend () -> Unit) {
    runApiOrBadRequest(BAD_QUERY_HINT, block)
}

private suspend fun ApplicationCall.runMemoryOrBadRequest(block: suspend () -> Unit) {
    runApiOrBadRequest(BAD_REQUEST_HINT, block)
}

@Suppress("TooGenericExceptionCaught") // argument boundary: classify every failure once
internal suspend fun runIllegalArgumentOrBadRequest(
    hint: String,
    badRequest: suspend (String) -> Unit,
    block: suspend () -> Unit,
): Unit = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    val reason: String? = classifyApiError(error).fold(
        badRequest = { it.reason },
        unavailable = { rethrowApiFailure(it.failure.cause) },
        unexpected = { rethrowApiFailure(it.cause) },
        fatal = { rethrowApiFailure(it.cause) },
    )
    badRequest(reason ?: hint)
}

private suspend fun ApplicationCall.runIllegalArgumentOrBadRequest(hint: String, block: suspend () -> Unit): Unit =
    runIllegalArgumentOrBadRequest(hint, { respondBadRequest(hint, it) }, block)

/** The live face of one supervised loop: read per request, never snapshotted at startup. */
internal fun workerHealth(handle: ProcessHandle<*>): WorkerHealth = WorkerHealth(
    name = handle.name.value,
    restarts = handle.restarts.value.value,
    heartbeatAgeMs = handle.heartbeatAge().inWholeMilliseconds,
)

fun Application.brainModule(
    config: Config,
    readiness: Readiness,
    bus: BusPipeline? = null,
    rag: RagService? = null,
    indexer: Indexer? = null,
    memory: MemoryService? = null,
    busProcess: ProcessHandle<*>? = null,
    workers: List<ProcessHandle<*>> = emptyList(),
    evalLedger: EvalLedger? = null,
    metricsRegistry: PrometheusMeterRegistry? = null,
    ragQueryLogger: RagQueryLogger? = null,
    answer: AnswerService? = null,
    embedReadStats: (() -> EmbedReadMetrics)? = null,
) {
    install(ContentNegotiation) { json(responseJson) }
    routing {
        get("/health") {
            call.respond(
                HealthResponse(
                    ReadyResponse.STATUS_OK,
                    VERSION,
                    config.snapshot(),
                    workers.map(::workerHealth),
                    embedRead = embedReadStats?.invoke(),
                ),
            )
        }
        get("/ready") {
            val report = readiness.check()
            val status = if (report.ok) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
            call.respond(status, report)
        }
        // E4: the same snapshots /bus/status, /rag/stats and /memory/status
        // answer, projected to the Prometheus text format. Pure projection —
        // no counter of its own, no cached value; a scrape re-reads the truth.
        // The Meter registry's families (the worker's cycle counters) append
        // after the snapshot families when the brain carries a registry.
        get("/metrics") {
            val snapshot = metricsSnapshot(bus, rag, memory, busProcess, embedReadStats?.invoke())
            val body = (renderMetrics(snapshot) + metricsRegistry?.scrape().orEmpty()).trimEnd('\n')
            call.respondText(if (body.isEmpty()) body else body + "\n", ContentType.parse(METRICS_CONTENT_TYPE))
        }
        if (bus != null) {
            get("/bus/status") { call.respond(bus.status(busProcess)) }
            // The per-turn cost ledger (audit): today's rollup and the newest
            // rows. Read-only projections of `turn_costs`.
            get("/costs/today") { call.respond(bus.costs.today()) }
            get("/costs/recent") {
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: TurnCosts.DEFAULT_LIMIT
                call.respond(bus.costs.recent(limit))
            }
        }
        if (rag != null) {
            post("/rag/query") {
                val request =
                    call.receiveBodyOrBadRequest<QueryRequest>("body must be {\"query\": string, \"k\"?: int}")
                        ?: return@post
                call.runRagOrBadRequest {
                    val retrievalMark = TimeSource.Monotonic.markNow()
                    val response = rag.query(request)
                    // The application-specific eval's raw material: what a real
                    // caller asked — logged in the English the store was searched
                    // with, never in the question's own language — and what the
                    // boundary served it. The source rides the X-Brain-Source
                    // header (QuerySource, total parse: unlabelled traffic is
                    // Agent); probe and eval rows insert pre-graded with a
                    // marker verdict, so they never enter the usage queue.
                    // Best-effort: a logging failure never breaks the serve path.
                    ragQueryLogger?.log(
                        response.searched ?: response.query,
                        response.hits,
                        retrievalMark.elapsedNow().inWholeMilliseconds,
                        QuerySource.parse(call.request.headers["X-Brain-Source"]),
                    )
                    call.respond(response)
                }
            }
            get("/rag/stats") { call.respond(rag.stats()) }
        }
        if (answer != null) {
            post("/rag/answer") {
                val request = call.receiveBodyOrBadRequest<AnswerRequest>(
                    "body must be {\"query\": string, \"k\"?: int}",
                ) ?: return@post
                call.runRagOrBadRequest {
                    val answerMark = TimeSource.Monotonic.markNow()
                    val attempt = answer.answer(request)
                    ragQueryLogger?.log(
                        attempt,
                        answerMark.elapsedNow().inWholeMilliseconds,
                        QuerySource.parse(call.request.headers["X-Brain-Source"]),
                    )
                    attempt.fold(
                        served = { result -> suspend { call.respond(result.response()) } },
                        failed = { result ->
                            suspend {
                                call.respond(
                                    HttpStatusCode.BadGateway,
                                    ErrorResponse(result.evidence.failure),
                                )
                            }
                        },
                    ).invoke()
                }
            }
        }
        if (memory != null) {
            post("/memory/search") {
                val request =
                    call.receiveBodyOrBadRequest<MemorySearchRequest>("body must be {\"query\": string, \"k\"?: int}")
                        ?: return@post
                call.runMemoryOrBadRequest {
                    call.respond(memory.search(request))
                }
            }
            post("/memory/save") {
                val request =
                    call.receiveBodyOrBadRequest<MemorySaveRequest>(
                        "body must be {\"kind\": string, \"content\": string}",
                    ) ?: return@post
                call.runMemoryOrBadRequest {
                    call.respond(HttpStatusCode.Created, memory.save(request))
                }
            }
            get("/memory/recent") {
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: MemoryService.DEFAULT_K
                call.runMemoryOrBadRequest {
                    val kind = call.request.queryParameters["kind"]?.let(MemoryKind::parse)
                    call.respond(memory.recent(limit, kind))
                }
            }
            get("/memory/quarantine") {
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: MemoryService.DEFAULT_K
                call.respond(memory.quarantined(limit))
            }
            get("/memory/status") { call.respond(memory.status()) }
        }
        if (indexer != null) {
            post("/rag/index") {
                val request =
                    call.receiveBodyOrBadRequest<IndexRequest>("body must be {\"globs\": [string]}")
                        ?: return@post
                val globs = request.globs.ifEmpty { readCorpusFile(config) }
                if (globs.isEmpty()) return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("no globs given and ${config.corpusFile} is empty or missing"))
                call.runIllegalArgumentOrBadRequest("bad globs") {
                    call.respond(indexer.indexGlobs(globs))
                }
            }
        }
        // The eval ledger as a read route: a caller chooses a model per turn by
        // reading the last matrix (`?matrix=true`) instead of re-running evals.
        if (evalLedger != null) {
            get("/eval/latest") {
                val suite = call.request.queryParameters["suite"]
                val matrix = call.request.queryParameters["matrix"]?.toBooleanStrictOrNull() ?: false
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: EvalLedger.DEFAULT_LIMIT
                call.respond(evalLedger.latest(suite = suite, matrix = matrix, limit = limit))
            }
            // U22: the fleet's metric evals (first-pass, rumbo) are measured by
            // scripts against the session store and land here — the ledger keeps
            // ONE writer, the brain.
            post("/eval/record") {
                val run = call.receiveBodyOrBadRequest<StoredRun>(
                    "body must be a StoredRun: suite, model, provider, passed, " +
                        "total, gate, ok, kind, axis",
                ) ?: return@post
                call.runIllegalArgumentOrBadRequest("bad metric run") {
                    call.respond(HttpStatusCode.Created, evalLedger.recordMetric(run))
                }
            }
        }
    }
}

fun readCorpusFile(config: Config): List<String> =
    if (java.nio.file.Files.exists(config.corpusFile)) {
        dev.lattenero.brain.rag.Corpus().parseGlobs(java.nio.file.Files.readString(config.corpusFile))
    } else {
        emptyList()
    }

/** The running HTTP engine and the JVM hook that stops it during shutdown. */
data class ManagedServer(val server: EmbeddedServer<*, *>, val shutdownHook: Thread)

object BrainServer {
    /** Grace for in-flight requests, then a hard stop bound: shutdown must terminate. */
    private const val SHUTDOWN_GRACE_MS = 2_000L
    private const val SHUTDOWN_TIMEOUT_MS = 10_000L

    /**
     * The HTTP server as a [kap.Resource]: acquisition starts the engine
     * without blocking, release stops it with the same grace/timeout bounds.
     * A JVM shutdown hook covers SIGTERM, where the coroutine scope may never
     * resume; normal cancellation and failures use the Resource release.
     * The parameter list mirrors the composition root's optional routes; a
     * bundle object would only hide the wiring the caller owns.
     */
    @Suppress("LongParameterList")
    fun resource(
        config: Config,
        readiness: Readiness,
        bus: BusPipeline?,
        rag: RagService?,
        indexer: Indexer?,
        memory: MemoryService?,
        busProcess: ProcessHandle<*>? = null,
        workers: List<ProcessHandle<*>> = emptyList(),
        evalLedger: EvalLedger? = null,
        metricsRegistry: PrometheusMeterRegistry? = null,
        ragQueryLogger: RagQueryLogger? = null,
        answer: AnswerService? = null,
        embedReadStats: (() -> EmbedReadMetrics)? = null,
    ): kap.Resource<ManagedServer> = kap.Resource(
        acquire = {
            val server = embeddedServer(CIO, host = config.httpHost, port = config.httpPort) {
                brainModule(
                    config, readiness, bus, rag, indexer, memory, busProcess, workers, evalLedger,
                    metricsRegistry, ragQueryLogger, answer, embedReadStats,
                )
            }
            server.start(wait = false)
            val hook = Thread(
                { server.stop(SHUTDOWN_GRACE_MS, SHUTDOWN_TIMEOUT_MS) },
                "agent-brain-http-shutdown",
            )
            Runtime.getRuntime().addShutdownHook(hook)
            log.info("agent-brain $VERSION listening on ${config.httpHost}:${config.httpPort}")
            ManagedServer(server, hook)
        },
        release = { managed ->
            runCatching { Runtime.getRuntime().removeShutdownHook(managed.shutdownHook) }
                .fold(onSuccess = { Unit }, onFailure = { Unit }) // JVM already shutting down: hook is running
            managed.server.stop(SHUTDOWN_GRACE_MS, SHUTDOWN_TIMEOUT_MS)
            log.info("agent-brain HTTP server stopped")
        },
    )
}
