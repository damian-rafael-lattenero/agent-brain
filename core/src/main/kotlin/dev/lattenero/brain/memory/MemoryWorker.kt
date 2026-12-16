package dev.lattenero.brain.memory

import arrow.core.Either
import dev.lattenero.brain.embeddings.EmbeddingProvider
import dev.lattenero.brain.embeddings.ProviderFailure
import dev.lattenero.brain.embeddings.classifyProviderFailure
import dev.lattenero.brain.rag.EmbedPipeline
import kap.Concurrency
import kap.Delay
import kap.HeartbeatInterval
import kap.Kap
import kap.MaxDelay
import kap.MaxRestarts
import kap.Meter
import kap.MetricName
import kap.Process
import kap.ProcessName
import kap.RestartDelay
import kap.RestartPolicy
import kap.Schedule
import kap.TagKey
import kap.TagValue
import kap.Tags
import kap.attempt
import kap.evalGraph
import kap.map
import kap.process
import kap.repeat
import kap.traverseSettled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val log = LoggerFactory.getLogger("agent-brain.memory")

@Serializable
data class WorkerReport(
    val scanned: Int,
    val processed: Int,
    val memories: Int,
    val merged: Int = 0,
    val reconciled: Int = 0,
    val quarantined: Int,
    val deferred: Int,
    val emptyTurns: Int,
)

/**
 * Why one turn's extraction failed — the three bins of the report, as values
 * (plan C1). The turn that produced the failure is known at the edge, so the
 * bins carry only what the edge needs to write the right row.
 */
sealed interface ExtractionFailure {
    fun <R> fold(
        invalid: (Invalid) -> R,
        gaveUp: (GaveUp) -> R,
        providerDown: (ProviderDown) -> R,
    ): R

    /** The model answered, but not with something we accept: quarantined with the raw output. */
    data class Invalid(val reason: String, val raw: String) : ExtractionFailure {
        override fun <R> fold(
            invalid: (Invalid) -> R,
            gaveUp: (GaveUp) -> R,
            providerDown: (ProviderDown) -> R,
        ): R = invalid(this)
    }

    /** The provider (chat or embed) could not answer: deferred, attempt counted, retried next cycle.
     *  [fromOpenBreaker] marks the special case measured 16/11: the rejection is the PROVIDER's
     *  self-healing state, not the turn's — the defer must NOT touch the attempt counter, or a
     *  single open breaker burns every queued turn to gave-up without a model call. */
    data class ProviderDown(
        val attempts: Int,
        val reason: String,
        val fromOpenBreaker: Boolean = false,
    ) : ExtractionFailure {
        override fun <R> fold(
            invalid: (Invalid) -> R,
            gaveUp: (GaveUp) -> R,
            providerDown: (ProviderDown) -> R,
        ): R = providerDown(this)
    }

    /** Deferred past the attempt cap: quarantined with the reason. */
    data class GaveUp(val attempts: Int, val reason: String) : ExtractionFailure {
        override fun <R> fold(
            invalid: (Invalid) -> R,
            gaveUp: (GaveUp) -> R,
            providerDown: (ProviderDown) -> R,
        ): R = gaveUp(this)
    }
}

/** What one turn yielded when nothing failed. */
sealed interface TurnOutcome {
    fun <R> fold(empty: () -> R, stored: (Stored) -> R): R
    fun storedOrNull(): Stored? = fold({ null }, { it })

    /** The transcript has neither prompt nor reply: nothing to extract, the turn is marked. */
    data object EmptyTurn : TurnOutcome {
        override fun <R> fold(empty: () -> R, stored: (Stored) -> R): R = empty()
    }

    /**
     * Extraction and embed landed and the turn is marked. [inserted] rows are
     * new; [merged] carries the identities of EXISTING rows that the insert
     * reinforced instead — a near-duplicate (cosine at or above
     * [MemoryDedup.SIMILARITY]) is a bump of the memory already stored, never
     * a pretended new row. [insertedIds] are the new rows' identities (B4's
     * edge builder walks exactly these, the reconcile pass seeds from them).
     * [reconciled] counts the verdict-driven state changes the reconcile pass
     * made on the new rows (invalidations plus Same-merges) — zero when no
     * reconciler is wired or every verdict skipped.
     */
    data class Stored(
        val inserted: Int,
        val merged: List<Long> = emptyList(),
        val insertedIds: List<Long> = emptyList(),
        val reconciled: Int = 0,
    ) : TurnOutcome {
        override fun <R> fold(empty: () -> R, stored: (Stored) -> R): R = stored(this)
    }
}

/**
 * The worker's knobs as ONE value: the batch size, the extraction concurrency,
 * the attempt cap and the verdict half-life the reconcile band's forgetting
 * exclusion reads (the same knob [MemoryService] ranks with).
 */
data class WorkerParams(
    val batch: Int = DEFAULT_BATCH,
    val extractionConcurrency: Int = DEFAULT_EXTRACTION_CONCURRENCY,
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    val halfLifeDays: Int = DEFAULT_HALF_LIFE_DAYS,
) {
    companion object {
        const val DEFAULT_BATCH = 10
        const val DEFAULT_EXTRACTION_CONCURRENCY = 1
        const val DEFAULT_MAX_ATTEMPTS = 5
        const val DEFAULT_HALF_LIFE_DAYS = 30
    }
}

/**
 * Polls the bus table for completed turns the memory has not seen, builds
 * the transcript, extracts, embeds, stores, marks. Idempotent by event id:
 * replaying the bus adds no turns (dedup) and a crash between insert and
 * mark is absorbed — the exact (event, kind, content) is skipped silently
 * by [MemoryStore.insertAllDeduped], and the unique index on
 * (event, kind, content) backs the raw insert path. Near-duplicates (cosine
 * at or above [MemoryDedup.SIMILARITY]) never land as new rows: the stored
 * memory is reinforced and [TurnOutcome.Stored] says merged honestly.
 * Failures are classified into the [ExtractionFailure] bins as values and
 * the edge writes the rows: invalid output goes to quarantine and the turn
 * is marked; a provider failure defers the turn (attempt counted, retried
 * next cycle); too many deferrals quarantine it with the reason.
 *
 * The batch runs through `traverseSettled` bounded by
 * [WorkerParams.extractionConcurrency]: every turn is attempted to completion,
 * no sibling cancels another, and the report is a fold over the settled
 * [Either]s. The default is ONE turn at a time (16/11 measured): the chat
 * runner is a single ollama process, so concurrent extractions only queue
 * behind each other — and each queued call burns its whole `chat_timeout_s`
 * budget waiting for the runner, turning a healthy provider into a wall of
 * timeouts. An unexpected settled failure (only the turn's own bookkeeping
 * can produce one, e.g. the transcript read) still crashes the cycle, as
 * before — the process restarts it.
 *
 * The early abort on an open circuit breaker (the old
 * `if (e is CircuitBreakerOpenException) break`) is a supervision policy
 * without a home: kap 5.0's Supervisor (OneForOne/AllForOne) is its
 * destination (plan C2). The interim, until the batching loop can host one:
 * an open breaker is just a fast provider failure — the turn lands in
 * [ExtractionFailure.ProviderDown] like any other outage and no exception
 * steers the loop.
 *
 * Phase G (2026-11-03) evaluated consuming [kap.Supervisor] here with kap
 * 5.0.0 actually on the classpath, and the verdict is that the documentation
 * above stands, not the consumption: the worker is ONE process whose body is
 * the whole batch — there are no per-turn children to watch — and a turn's
 * failure is a VALUE ([ExtractionFailure] as `Either.Left`), not a crashing
 * child. A Supervisor restarts bodies; restarting a turn whose provider is
 * down re-runs it against the same open breaker (a restart cannot fix it),
 * and raising the bins into exceptions to make them "supervisable" would
 * undo plan C1. If a batch-wide short-circuit is ever wanted again, its
 * lawful home is a fold decision over the settled Eithers (a stop predicate,
 * as a value), not supervision — the old `break` was exactly the
 * exception-as-control-flow R4 bans.
 */
// The constructor IS the dependency surface (store, providers, policy, edges,
// meter); a config object would hide the wiring the composition root owns.
@Suppress("LongParameterList")
class MemoryWorker(
    private val store: MemoryStore,
    private val extractor: MemoryExtractor,
    private val embed: EmbedPipeline,
    private val reconciler: MemoryReconciler? = null,
    private val params: WorkerParams = WorkerParams(),
    private val edges: EdgeBuilder? = null,
    /** The cycle counters ride the kap Meter SPI; [Meter.Noop] is the strict OFF. */
    private val meter: Meter = Meter.Noop,
) {
    // The turn outcome is a dimension, not a family per shape.
    private val processedTags = Tags.of(TagKey("outcome") to TagValue("processed"))
    private val deferredTags = Tags.of(TagKey("outcome") to TagValue("deferred"))
    private val quarantinedTags = Tags.of(TagKey("outcome") to TagValue("quarantined"))
    private val emptyTags = Tags.of(TagKey("outcome") to TagValue("empty"))

    suspend fun processOnce(): WorkerReport {
        val pending = store.pendingTurns(params.batch, params.maxAttempts)
        val settled: List<Result<Either<ExtractionFailure, TurnOutcome>>> =
            pending
                .traverseSettled(Concurrency(params.extractionConcurrency)) { turn -> Kap { processTurn(turn) } }
                .evalGraph()
        val start = WorkerReport(
            scanned = pending.size,
            processed = 0,
            memories = 0,
            merged = 0,
            quarantined = 0,
            deferred = 0,
            emptyTurns = 0,
        )
        val report = settled.fold(start) { acc, result ->
            result.getOrThrow().fold(
                { failure -> acc.binned(failure) },
                { outcome -> acc.completed(outcome) },
            )
        }
        record(report)
        return report
    }

    /** One cycle's facts as counters: only what a DB row or a log line never shows. */
    private fun record(report: WorkerReport) {
        meter.increment(MetricName("brain.worker.cycles"))
        repeat(report.processed) { meter.increment(MetricName("brain.worker.turns"), processedTags) }
        repeat(report.deferred) { meter.increment(MetricName("brain.worker.turns"), deferredTags) }
        repeat(report.quarantined) { meter.increment(MetricName("brain.worker.turns"), quarantinedTags) }
        repeat(report.emptyTurns) { meter.increment(MetricName("brain.worker.turns"), emptyTags) }
        repeat(report.memories) { meter.increment(MetricName("brain.worker.memories")) }
        repeat(report.merged) { meter.increment(MetricName("brain.worker.merged")) }
    }

    /**
     * One turn, one settled outcome — the bins are the signature (plan C1).
     * An empty transcript is decided before the attempt; everything the
     * attempt raises is classified into [ExtractionFailure] at this edge and
     * the edge writes the rows ([quarantineOrDefer]); a failure of the
     * bookkeeping itself (transcript read, mark of an empty turn) is not a
     * bin — it propagates and the cycle crashes, as before.
     */
    private suspend fun processTurn(turn: MemoryStore.PendingTurn): Either<ExtractionFailure, TurnOutcome> {
        val transcript = store.transcript(turn)
        if (transcript.isEmpty) {
            store.markProcessed(turn.eventId)
            return Either.Right(TurnOutcome.EmptyTurn)
        }
        val settled = attempt(transcript, turn).evalGraph()
        settled.onLeft { quarantineOrDefer(it, transcript, turn) }
        settled.onRight { buildEdges(transcript, it) }
        return settled
    }

    /** The attempt: extract, embed, insert (dedup-aware), reconcile; failures converted at this boundary. */
    private fun attempt(
        transcript: Transcript,
        turn: MemoryStore.PendingTurn,
    ): Kap<Either<ExtractionFailure, TurnOutcome>> =
        Kap {
            val extraction = extractor.extract(transcript).evalGraph()
            val items = extraction.items
            val vectors = if (items.isEmpty()) emptyList() else embed.embedAll(items.map { it.second }).evalGraph()
            val rows = items.zip(vectors) { (kind, content), vector -> MemoryStore.MemoryRow(kind, content, vector) }
            val report = store.insertAllDeduped(
                transcript,
                embed.model,
                rows,
                MemoryStore.DuplicatePolicy.JUDGE,
            )
            store.markProcessed(turn.eventId)
            // The verdict-driven second stage: every unresolved row (this turn
            // and any earlier chat outage) is judged against the full semantic
            // band. The turn is already marked, so a skipped verdict loses
            // nothing — the row stays pending and the next cycle retries it.
            val reconciliation = reconciler?.reconcilePending(embed.model, params.halfLifeDays)
            // A Same verdict absorbs the provisional row this turn inserted.
            // Report it as merged (not as a surviving memory) and keep it out
            // of the edge builder's input: the row no longer exists.
            val absorbed = reconciliation?.pairs.orEmpty()
                .filter { it.action == ReconcileAction.MergeIntoOld && it.newId in report.insertedIds }
                .map { it.newId }
            val finalReport = report.copy(
                inserted = report.inserted - absorbed.size,
                merged = report.merged + absorbed,
                insertedIds = report.insertedIds.filterNot { it in absorbed },
            )
            StoredTurn(finalReport, reconciliation?.changes ?: 0)
        }
            .attempt()
            .map { settled ->
                settled.fold(
                    { failure ->
                        Either.Left(classify(failure, turn.attempts, params.maxAttempts))
                    },
                    { stored ->
                        Either.Right(
                            TurnOutcome.Stored(
                                stored.report.inserted,
                                stored.report.merged,
                                stored.report.insertedIds,
                                stored.reconciled,
                            ),
                        )
                    },
                )
            }

    /**
     * B4's honest degrade: the turn's edges are built AFTER the write landed,
     * and their failure is logged, never raised — the memory write stands
     * regardless of what the graph pass did.
     */
    private suspend fun buildEdges(transcript: Transcript, outcome: TurnOutcome) {
        val stored = outcome.storedOrNull()?.takeIf { it.insertedIds.isNotEmpty() } ?: return
        val builder = edges ?: return
        builder.forTurn(transcript.sessionId, transcript.turnId, stored.insertedIds).fold(
            built = { result -> if (result.total > 0) log.debug("memory edges built: {}", result) },
            failed = { result -> log.warn("memory edge building degraded: {}", result.reason) },
        )
    }

    /**
     * The edge where the bins turn back into rows — the same rows in the same
     * cases as the try/catch this replaced. Quarantine is a write, not a
     * value: it lives here and nowhere in the taxonomy.
     */
    private suspend fun quarantineOrDefer(
        failure: ExtractionFailure,
        transcript: Transcript,
        turn: MemoryStore.PendingTurn,
    ) {
        failure.fold(
            invalid = {
                suspend {
                    store.quarantine(transcript, turn.eventId, "invalid extraction: ${it.reason}", it.raw)
                    store.markProcessed(turn.eventId)
                }
            },
            gaveUp = {
                suspend {
                    val reason = "gave up after ${it.attempts} attempts: ${it.reason}"
                    store.quarantine(transcript, turn.eventId, reason, "")
                    store.markProcessed(turn.eventId)
                }
            },
            providerDown = {
                suspend {
                    // A breaker-open rejection is the provider's self-healing
                    // state, not progress on the turn: the attempt counter stays
                    // UNTOUCHED (16/11: 13 queued turns burned 0->5 through
                    // bumpAttempts-per-cycle on an open breaker). Real provider
                    // outages keep counting — the cap still gives up eventually.
                    if (!it.fromOpenBreaker) store.bumpAttempts(turn.eventId)
                    log.warn(
                        "memory extraction deferred for {} (attempt {}): {}",
                        turn.eventId, it.attempts, it.reason,
                    )
                }
            },
        ).invoke()
    }

    /**
     * The supervised worker: one cycle per cadence, and a [RestartPolicy] — not
     * a `recover` around the body — owns failures, so a crash anywhere in the
     * cycle restarts the loop instead of silently ending it.
     */
    fun process(interval: Duration, restart: RestartPolicy = defaultRestart(interval)): Process<WorkerReport> {
        require(interval > Duration.ZERO) { "poll interval must be strictly positive, was $interval" }
        return Kap { processOnce() }
            .repeat(Schedule.spaced(Delay(interval)))
            .process(
                name = ProcessName(PROCESS_NAME),
                restart = restart,
                heartbeatEvery = HeartbeatInterval(HEARTBEAT_EVERY),
                onRestart = { attempt, error, nextDelay ->
                    log.warn(
                        "memory worker failed (restart {} in {}): {}",
                        attempt.value, nextDelay.value, error.toString(),
                    )
                },
            )
    }

    /** Runs the process for the caller's lifetime (CLI `memory run`); cancellation stops it. */
    suspend fun run(interval: Duration) {
        coroutineScope { process(interval).startIn(this).await() }
    }

    companion object {
        const val PROCESS_NAME = "memory-worker"

        /** One stored turn as the attempt graph carries it: the insert report plus the reconcile count. */
        private data class StoredTurn(val report: MemoryStore.InsertReport, val reconciled: Int)

        /**
         * The taxonomy, pure and total: any failure of one attempt lands in
         * exactly one bin. Invalid output is its own bin; any other failure
         * defers until the attempt cap, then gives up. An open circuit
         * breaker needs no case of its own (plan C2): it is the provider
         * failing fast, i.e. [ExtractionFailure.ProviderDown].
         *
         * 16/11 measured correction to the interim: a breaker-open rejection
         * must NOT consume the turn's attempt budget. It is the PROVIDER's
         * state (self-healing within the reset window), not the turn's — one
         * giant turn opening the breaker burned 12 queued turns to gave-up
         * without a single model call reaching the provider. The breaker-open
         * failure defers for free, at the CURRENT attempt count, for as long
         * as the breaker stays open.
         */
        @Suppress("TooGenericExceptionCaught") // every non-cancellation attempt failure gets a bin
        internal fun classify(e: Throwable, attemptsSoFar: Int, maxAttempts: Int): ExtractionFailure {
            fun providerAttempt(attempts: Int, failure: ProviderFailure, fromOpenBreaker: Boolean): ExtractionFailure =
                if (attempts >= maxAttempts) {
                    ExtractionFailure.GaveUp(attempts, failure.reason)
                } else {
                    ExtractionFailure.ProviderDown(attempts, failure.reason, fromOpenBreaker)
                }

            // ExtractionInvalid is content, not a provider failure: it keeps
            // its own bin; every other failure folds the shared provider ADT.
            return try {
                throw e
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: ExtractionInvalid) {
                ExtractionFailure.Invalid(invalid.reason, invalid.raw)
            } catch (other: Throwable) {
                classifyProviderFailure(other).fold(
                    timedOut = { providerAttempt(attemptsSoFar + 1, it, fromOpenBreaker = false) },
                    transport = { providerAttempt(attemptsSoFar + 1, it, fromOpenBreaker = false) },
                    breakerOpen = { providerAttempt(attemptsSoFar, it, fromOpenBreaker = true) },
                    delegate = { providerAttempt(attemptsSoFar + 1, it, fromOpenBreaker = false) },
                    unexpected = { providerAttempt(attemptsSoFar + 1, it, fromOpenBreaker = false) },
                )
            }
        }

        /** The heartbeat answers "is the process there", never "did the cycle finish". */
        val HEARTBEAT_EVERY = 10.seconds

        /** Positive base (the cadence), exponential backoff, finite cap: the convergence law. */
        fun defaultRestart(interval: Duration): RestartPolicy =
            RestartPolicy.exponential(
                base = RestartDelay(interval),
                max = MaxDelay(RESTART_MAX_DELAY),
                maxRestarts = MaxRestarts(RESTART_MAX),
            )

        val RESTART_MAX_DELAY = 60.seconds
        const val RESTART_MAX = 8
    }

    /** The failure bins, counted: invalid and gave-up quarantined, provider-down deferred. */
    private fun WorkerReport.binned(failure: ExtractionFailure): WorkerReport = failure.fold(
        invalid = { copy(quarantined = quarantined + 1) },
        gaveUp = { copy(quarantined = quarantined + 1) },
        providerDown = { copy(deferred = deferred + 1) },
    )

    /** The outcomes, counted: empty turns alone; stored turns with rows, merges and verdict changes. */
    private fun WorkerReport.completed(outcome: TurnOutcome): WorkerReport = outcome.fold(
        empty = { copy(emptyTurns = emptyTurns + 1) },
        stored = {
            copy(
                processed = processed + 1,
                memories = memories + it.inserted,
                merged = merged + it.merged.size,
                reconciled = reconciled + it.reconciled,
            )
        },
    )
}

/**
 * The memory taxonomy as a type (was: Extraction.KIND_* strings plus a
 * runtime KINDS set the service validated by hand): the wire string rides
 * [SerialName] and [wire], so a JSON body with an off-taxonomy kind fails
 * the decode (the 400 seam) and a string edge converts through [parse].
 * The database keeps storing and returning the wire string, so rows written
 * before this type (or by any other writer) still read back untouched.
 */
@Serializable
enum class MemoryKind(val wire: String) {
    @SerialName("fact") FACT("fact"),
    @SerialName("decision") DECISION("decision"),
    @SerialName("preference") PREFERENCE("preference"),
    @SerialName("summary") SUMMARY("summary");

    companion object {
        /** The taxonomy as a message ("fact, decision, preference, summary"). */
        val WIRES: String = entries.joinToString(", ") { it.wire }

        /**
         * The typed conversion at a string edge: an off-taxonomy wire is a
         * [MemoryRequestException], whose caller's seam (the HTTP 400 route,
         * the CLI dispatcher) answers the error.
         */
        fun parse(wire: String): MemoryKind = entries.firstOrNull { it.wire == wire }
            ?: throw MemoryRequestException("kind must be one of $WIRES")
    }
}

@Serializable
data class MemorySearchRequest(val query: String, val k: Int = MemoryService.DEFAULT_K)

@Serializable
data class MemorySaveRequest(val kind: MemoryKind, val content: String, val sessionId: String? = null)

/**
 * The search response with B4's ADDITIVE graph surface: [related] hangs 1-hop
 * neighbors off the top hits through memory_edges (deduped, edge-weight first
 * in the ranking, capped per hit and globally — the pure [traverse]'s law).
 * Existing fields are untouched.
 */
@Serializable
data class MemorySearchResponse(
    val query: String,
    val embedModel: String,
    val memories: List<Memory>,
    // ALWAYS on the wire — the graph leg is additive but its CONTRACT is not
    // optional: an empty graph reads as `"related": []`, never as an absent key.
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val related: List<RelatedMemory> = emptyList(),
)

class MemoryRequestException(message: String) : IllegalArgumentException(message)

/** One bound and one message for every memory-list read (service, CLI, HTTP). */
internal fun checkMemoryLimit(limit: Int) {
    if (limit !in 1..MemoryService.MAX_K) {
        throw MemoryRequestException("limit must be between 1 and ${MemoryService.MAX_K}")
    }
}

// The constructor is the dependency surface: store, embedder, extractor,
// lifecycle knob, graph, edge builder and the verdict pass. A bundle object
// would hide the wiring the composition root owns.
@Suppress("LongParameterList")
class MemoryService(
    private val provider: EmbeddingProvider,
    private val store: MemoryStore,
    private val extractor: MemoryExtractor,
    private val halfLifeDays: Int,
    private val graph: MemoryGraphStore? = null,
    private val edges: EdgeBuilder? = null,
    /** The same judge-before-merge pass the worker uses; null keeps the row pending. */
    private val reconciler: MemoryReconciler? = null,
) {
    suspend fun search(request: MemorySearchRequest): MemorySearchResponse {
        val text = request.query.trim()
        if (text.isEmpty()) throw MemoryRequestException("query must not be empty")
        if (request.k !in 1..MAX_K) throw MemoryRequestException("k must be between 1 and $MAX_K")
        val vector = provider.embed(listOf(text)).single()
        val lifecycle = Lifecycle.Params(halfLifeDays)
        val ranked: List<Memory> = store.search(vector, text, provider.model, request.k, lifecycle)
        return MemorySearchResponse(text, provider.model, ranked, related(ranked, vector))
    }

    /**
     * B4's traversal over the hits: 1-hop neighbors through memory_edges,
     * fetched alive on both ends, ranked and capped by the pure [traverse].
     * The graph leg is additive and honest — unwired (or no hits), the field
     * is empty.
     */
    private suspend fun related(hits: List<Memory>, queryEmbedding: FloatArray): List<RelatedMemory> {
        if (graph == null || hits.isEmpty()) return emptyList()
        val candidates = graph.relatedCandidates(hits, queryEmbedding, provider.model, Lifecycle.Params(halfLifeDays))
        return traverse(hits.map { it.id }, candidates)
    }

    /** The manual save's edge pass — the same honest degrade as the worker's: log, never raise. */
    private suspend fun buildEdges(id: Long) {
        val builder = edges ?: return
        builder.forMemory(id).fold(
            built = { outcome -> if (outcome.total > 0) log.debug("memory edges built: {}", outcome) },
            failed = { outcome -> log.warn("memory edge building degraded: {}", outcome.reason) },
        )
    }

    /**
     * A manual save follows the worker's truth-preserving path: insert the
     * claim provisionally, then let the same reconciler decide Same / Supersede
     * / Distinct. The old `saveManual` dedup merged a near-duplicate before a
     * judge could see it, so a correction above cosine 0.90 was silently lost.
     *
     * The surviving row is returned: Same returns the reinforced old row,
     * Supersede returns the new claim, Distinct/skipped returns the new row.
     * A skipped verdict leaves the row pending for the worker.
     */
    suspend fun save(request: MemorySaveRequest): Memory {
        val content = request.content.trim()
        if (content.length < MemoryExtractor.MIN_ITEM_CHARS) throw MemoryRequestException("content too short")
        val clipped = content.take(MemoryExtractor.MAX_ITEM_CHARS)
        val vector = provider.embed(listOf(clipped)).single()
        val id = store.saveRaw(
            MemoryStore.MemoryRow(request.kind.wire, clipped, vector),
            provider.model,
            request.sessionId,
        )
        if (reconciler == null) {
            // No judge wired: this is a direct whole-memory save, not a
            // provisional worker candidate.
            store.markReconciled(id)
        }
        val reconciled = reconciler?.reconcileOne(id, provider.model, halfLifeDays)
        val survivorId = reconciled
            ?.takeIf { it.action == ReconcileAction.MergeIntoOld }
            ?.oldId
            ?: id
        buildEdges(survivorId)
        return store.byId(survivorId)
            ?: Memory(survivorId, request.kind.wire, clipped, request.sessionId, null, 1.0, "")
    }

    suspend fun recent(limit: Int, kind: MemoryKind?): List<Memory> {
        checkMemoryLimit(limit)
        return store.recent(limit, kind?.wire)
    }

    suspend fun quarantined(limit: Int): List<QuarantineRow> = store.quarantined(limit.coerceIn(1, MAX_K))

    /**
     * Independent counts in parallel, three plain values: one typed graph.
     * The complexity is the field count of the status surface, not branching
     * logic: the @KapTypeSafe builder requires one `.with` per field.
     */
    @Suppress("CyclomaticComplexMethod")
    suspend fun status(): MemoryStatus {
        val lifecycle: LifecycleCounts = store.lifecycleCounts(halfLifeDays)
        return kap(::MemoryStatus)
            .with { pendingTurns from store.countPending() }
            .with { processedTurns from store.countProcessed() }
            .with { memories from store.countMemories() }
            .with { active from lifecycle.active }
            .with { cooling from lifecycle.cooling }
            .with { archived from lifecycle.archived }
            .with { superseded from store.countSuperseded() }
            .with { byKind from store.countByKind() }
            .with { quarantined from store.countQuarantined() }
            .with { breaker from extractor.breaker.currentState.name }
            .with { chatModel from extractor.model }
            .with { embedModel from provider.model }
            .with { edgesByKind from graph?.countByKind().orEmpty() }
            .with { reconciliationsPending from store.countPendingReconciliations() }
            .evalGraph()
    }

    companion object {
        const val DEFAULT_K = 5
        const val MAX_K = 50
    }
}
