package dev.lattenero.brain.memory

import arrow.core.Either
import dev.lattenero.brain.embeddings.ProviderFailure
import dev.lattenero.brain.embeddings.classifyProviderFailure
import dev.lattenero.brain.embeddings.foldDefault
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
import kap.process
import kap.repeat
import kap.traverseSettled
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.time.OffsetDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val LOGGER_NAME = "agent-brain.memory"
private const val DEFERRED_LINE = "correction extraction deferred for {} (stays pending): {}"
private const val DEFERRED_BREAKER_LINE = "correction extraction deferred for {} (breaker open, stays pending)"
private const val NO_RULE_BLANK_LINE = "correction closed as no-rule for {} (blank text, never re-queued)"
private const val DEGRADED_RETRY_LINE = "correction extraction degraded for {} (attempt {}/{}, stays pending): {}"
private const val GAVE_UP_LINE = "correction extraction gave up for {} after {} attempts (no-rule): {}"
private const val TAG_OUTCOME = "outcome"
private const val METRIC_CYCLES = "brain.corrections.cycles"
private const val METRIC_ROWS = "brain.corrections.rows"
private const val OUTCOME_DEGRADED = "degraded"
private const val OUTCOME_DEFERRED = "deferred"

private val log = LoggerFactory.getLogger(LOGGER_NAME)

/**
 * Where one correction's attempt landed — the bins as values (plan U8).
 * The bus never breaks and the owner's row is never deleted: it either
 * becomes [Proposed], stays pending with bounded budget ([Degraded]),
 * parks at no-rule forever ([NoRule]), or stays pending without spending
 * an attempt because the provider is down ([Deferred]).
 */
sealed interface CorrectionOutcome {
    fun <R> fold(
        proposed: (Proposed) -> R,
        degraded: (Degraded) -> R,
        noRule: (NoRule) -> R,
        deferred: (Deferred) -> R,
    ): R

    /** The extractor yielded a rule sentence; the row flipped to proposed. */
    data class Proposed(val id: String, val candidate: String) : CorrectionOutcome {
        override fun <R> fold(
            proposed: (Proposed) -> R,
            degraded: (Degraded) -> R,
            noRule: (NoRule) -> R,
            deferred: (Deferred) -> R,
        ): R = proposed(this)
    }

    /** The judge gave no usable rule and budget remains: one attempt recorded, stays pending. */
    data class Degraded(val id: String, val reason: String) : CorrectionOutcome {
        override fun <R> fold(
            proposed: (Proposed) -> R,
            degraded: (Degraded) -> R,
            noRule: (NoRule) -> R,
            deferred: (Deferred) -> R,
        ): R = degraded(this)
    }

    /** Terminal for extraction: blank words or attempt budget spent; status is no-rule. */
    data class NoRule(val id: String, val reason: String) : CorrectionOutcome {
        override fun <R> fold(
            proposed: (Proposed) -> R,
            degraded: (Degraded) -> R,
            noRule: (NoRule) -> R,
            deferred: (Deferred) -> R,
        ): R = noRule(this)
    }

    /** The provider (chat) could not answer: the row is untouched (0 attempts spent) and STAYS pending. */
    data class Deferred(val id: String, val reason: String) : CorrectionOutcome {
        override fun <R> fold(
            proposed: (Proposed) -> R,
            degraded: (Degraded) -> R,
            noRule: (NoRule) -> R,
            deferred: (Deferred) -> R,
        ): R = deferred(this)
    }
}

/** One pass's facts as one value: what the cycle scanned and where every row landed. */
@Serializable
data class CorrectionReport(
    val scanned: Int,
    val proposed: Int = 0,
    val degraded: Int = 0,
    val noRule: Int = 0,
    val deferred: Int = 0,
)

/** The worker's knobs as ONE value: the bounded batch and retry budget per row. */
data class CorrectionParams(
    val batch: Int = DEFAULT_BATCH,
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    companion object {
        /** A small batch per pass: one chat call per row, never a wall of calls. */
        const val DEFAULT_BATCH = 8

        /** Maximum degraded extractions per row before no-rule (MemoryWorker's attempt budget). */
        const val DEFAULT_MAX_ATTEMPTS: Int = WorkerParams.DEFAULT_MAX_ATTEMPTS
    }
}

/**
 * Polls the corrections table for pending rows with remaining attempt budget,
 * turns the owner's words into a rule sentence (ONE chat call each on non-blank
 * text, bounded by [CorrectionParams.batch]), and stamps the outcome. Idempotent
 * by row id: insert-or-ignore ingest adds nothing on replay, and only `pending`
 * rows with `attempts < maxAttempts` ever re-enter the queue.
 *
 * Terminal vs transient (silence is a lie, but unbounded retries are a leak):
 * blank input words (stop/cancel events carry none) close once at no-rule with
 * no model call and one log line. A judge miss on non-blank words records one
 * attempt: below [CorrectionParams.maxAttempts] it stays pending (Degraded);
 * at the cap it parks at no-rule (NoRule). A provider outage leaves the row
 * untouched (Deferred, zero attempts spent). The pass runs ONE row at a time
 * (the 16/11 measured lesson: one chat runner, concurrency only queues).
 */
class CorrectionWorker(
    private val store: CorrectionStore,
    private val extractor: CorrectionExtractor,
    private val params: CorrectionParams = CorrectionParams(),
    private val meter: Meter = Meter.Noop,
) {
    private val proposedTags = Tags.of(TagKey(TAG_OUTCOME) to TagValue(CorrectionStatus.PROPOSED.wire))
    private val degradedTags = Tags.of(TagKey(TAG_OUTCOME) to TagValue(OUTCOME_DEGRADED))
    private val noRuleTags = Tags.of(TagKey(TAG_OUTCOME) to TagValue(CorrectionStatus.NO_RULE.wire))
    private val deferredTags = Tags.of(TagKey(TAG_OUTCOME) to TagValue(OUTCOME_DEFERRED))

    suspend fun processOnce(): CorrectionReport {
        val pending = store.pending(params.batch, params.maxAttempts)
        val settled: List<Result<CorrectionOutcome>> =
            pending.traverseSettled(Concurrency(EXTRACTION_CONCURRENCY)) { row -> Kap { processRow(row) } }.evalGraph()
        val report = settled.fold(CorrectionReport(scanned = pending.size)) { acc, result ->
            acc.completed(result.getOrThrow())
        }
        record(report)
        return report
    }

    /** One cycle's facts as counters: only what a DB row or a log line never shows. */
    private fun record(report: CorrectionReport) {
        meter.increment(MetricName(METRIC_CYCLES))
        repeat(report.proposed) { meter.increment(MetricName(METRIC_ROWS), proposedTags) }
        repeat(report.degraded) { meter.increment(MetricName(METRIC_ROWS), degradedTags) }
        repeat(report.noRule) { meter.increment(MetricName(METRIC_ROWS), noRuleTags) }
        repeat(report.deferred) { meter.increment(MetricName(METRIC_ROWS), deferredTags) }
    }

    /**
     * One row, one settled outcome — the bins are the signature, and every
     * failure of the attempt is classified AT this edge, never thrown across
     * the cycle. Blank words are decided before any provider call.
     */
    private suspend fun processRow(row: CorrectionRow): CorrectionOutcome {
        if (row.text.isBlank()) {
            store.parkNoRule(row.id, OffsetDateTime.now())
            log.info(NO_RULE_BLANK_LINE, row.id)
            return CorrectionOutcome.NoRule(row.id, CorrectionExtractor.BLANK_TEXT_REASON)
        }
        val settled = extractor.extract(row.text).attempt().evalGraph()
        return settled.fold(
            { error -> deferred(row, error) },
            { extracted ->
                extracted.fold(
                    { invalid -> degraded(row, invalid) },
                    { candidate ->
                        store.markExtracted(row.id, candidate, OffsetDateTime.now())
                        CorrectionOutcome.Proposed(row.id, candidate)
                    },
                )
            },
        )
    }

    /** The provider failed: the row is untouched (stays pending, 0 attempts spent), one honest line. */
    private fun deferred(row: CorrectionRow, error: Throwable): CorrectionOutcome {
        val failure = classifyProviderFailure(error)
        return failure.foldDefault(
            base = { deferredOutcome(row, it) },
            breakerOpen = {
                // An open breaker is the provider's self-healing state (16/11 law):
                // it reads like any other outage here — the row stays pending for free.
                log.warn(DEFERRED_BREAKER_LINE, row.id)
                CorrectionOutcome.Deferred(row.id, it.reason)
            },
        )
    }

    private fun deferredOutcome(row: CorrectionRow, failure: ProviderFailure): CorrectionOutcome {
        log.warn(DEFERRED_LINE, row.id, failure.reason)
        return CorrectionOutcome.Deferred(row.id, failure.reason)
    }

    /** One judge miss: stamp the attempt once, then fold the pure decision into one log line and outcome. */
    private suspend fun degraded(row: CorrectionRow, invalid: ExtractionInvalid): CorrectionOutcome {
        store.markDegradedAttempt(row.id, OffsetDateTime.now(), params.maxAttempts)
        return degradedDecision(row.attempts, params.maxAttempts).fold(
            retry = { decision ->
                log.warn(DEGRADED_RETRY_LINE, row.id, decision.attemptsAfter, params.maxAttempts, invalid.reason)
                CorrectionOutcome.Degraded(row.id, invalid.reason)
            },
            exhausted = { decision ->
                log.warn(GAVE_UP_LINE, row.id, decision.attemptsAfter, invalid.reason)
                CorrectionOutcome.NoRule(row.id, invalid.reason)
            },
        )
    }

    /**
     * The supervised worker: one cycle per cadence, and a [RestartPolicy] —
     * the MemoryWorker's own pattern — owns failures, so a crash anywhere in
     * the cycle restarts the loop instead of silently ending it.
     */
    fun process(interval: Duration, restart: RestartPolicy = defaultRestart(interval)): Process<CorrectionReport> {
        require(interval > Duration.ZERO) { "poll interval must be strictly positive, was $interval" }
        return Kap { processOnce() }
            .repeat(Schedule.spaced(Delay(interval)))
            .process(
                name = ProcessName(PROCESS_NAME),
                restart = restart,
                heartbeatEvery = HeartbeatInterval(HEARTBEAT_EVERY),
                onRestart = { attempt, error, nextDelay ->
                    log.warn(
                        "correction worker failed (restart {} in {}): {}",
                        attempt.value, nextDelay.value, error.toString(),
                    )
                },
            )
    }

    /** Runs the process for the caller's lifetime (serve); cancellation stops it. */
    suspend fun run(interval: Duration) {
        coroutineScope { process(interval).startIn(this).await() }
    }

    companion object {
        const val PROCESS_NAME = "correction-worker"

        /** One row at a time: the chat runner is ONE process (the 16/11 measured lesson). */
        const val EXTRACTION_CONCURRENCY = 1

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

        /**
         * Pure bounded-retry law: one more degraded attempt after [attemptsSoFar]
         * brings the total to [attemptsSoFar] + 1; it is exhausted iff that total
         * reaches [maxAttempts]. Total on Int, touches no clock, DB or provider,
         * and mirrors markDegradedAttempt's SQL condition `attempts + 1 >= maxAttempts`.
         */
        internal fun degradedDecision(attemptsSoFar: Int, maxAttempts: Int): DegradedDecision {
            val attemptsAfter = attemptsSoFar + 1
            return if (attemptsAfter >= maxAttempts) {
                DegradedDecision.Exhausted(attemptsAfter)
            } else {
                DegradedDecision.Retry(attemptsAfter)
            }
        }
    }
}

/** The pure decision after one judge miss — the retry cap as a value. */
internal sealed interface DegradedDecision {
    val attemptsAfter: Int

    fun <R> fold(retry: (Retry) -> R, exhausted: (Exhausted) -> R): R

    /** Budget remains: stays pending, next pass may try again. */
    data class Retry(override val attemptsAfter: Int) : DegradedDecision {
        override fun <R> fold(retry: (Retry) -> R, exhausted: (Exhausted) -> R): R = retry(this)
    }

    /** Budget spent: parks to no-rule, leaves the queue. */
    data class Exhausted(override val attemptsAfter: Int) : DegradedDecision {
        override fun <R> fold(retry: (Retry) -> R, exhausted: (Exhausted) -> R): R = exhausted(this)
    }
}

/** The outcomes, counted: proposed rows alone; degraded, no-rule and deferred bins by name. */
private fun CorrectionReport.completed(outcome: CorrectionOutcome): CorrectionReport = outcome.fold(
    proposed = { copy(proposed = proposed + 1) },
    degraded = { copy(degraded = degraded + 1) },
    noRule = { copy(noRule = noRule + 1) },
    deferred = { copy(deferred = deferred + 1) },
)
