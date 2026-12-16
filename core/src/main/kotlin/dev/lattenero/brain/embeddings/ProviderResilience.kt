package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.Delay
import kap.Kap
import kap.RepeatCount
import kap.Schedule
import kap.Timeout
import kap.recoverWith
import kap.retry
import kap.timeoutAsFailure
import kap.withCircuitBreaker
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The provider-call defaults (ONE home; the pipelines and the composition root share them). */
object ProviderResilience {
    const val DEFAULT_BREAKER_FAILURES = 5
    val DEFAULT_BREAKER_RESET: Duration = 30.seconds

    /**
     * The Python F79e lesson (the bot's transport breaker): ONE successful
     * probe in HalfOpen must NOT close the circuit — a provider that
     * answers once and breaks again would flap it open/closed forever.
     * The circuit closes on the SECOND consecutive probe success; a failed
     * probe reopens it. kap 4.x could not express this (it closed with 1);
     * the `successThreshold` unlock (kap 5.0) exists for exactly this.
     */
    const val DEFAULT_BREAKER_SUCCESS_THRESHOLD = 2
    const val DEFAULT_ATTEMPTS = 3
}

/**
 * The ONE retry+breaker chain every provider call wears (was: two copies in
 * EmbedPipeline.embedBatch and MemoryExtractor.extract). The call times out
 * as a FAILURE (so it is retryable — a plain kap `timeout` is a
 * CancellationException that `retry` rethrows by law) and is retried with a
 * FRESH jittered-exponential [Schedule] per call (Schedule instances may
 * hold state; the factory overload exists exactly for that), then guarded
 * by the circuit breaker. The phase trace stays at the call site (each
 * phase names itself), as does the retry log (each pipeline says what it
 * retries).
 *
 * The optional [translateFailure] is the pure mapper over [ProviderFailure]
 * applied at the chain's edge through kap's recoverWith, after the breaker:
 * every non-cancellation failure is classified once into the ADT and crosses
 * the mapper once, continuing as [Kap.failed] of the mapped error. The
 * identity default rethrows each case's cause, keeping kap's own vocabulary;
 * a caller with a domain error folds the ADT inside the graph here instead
 * of wrapping evalGraph in a try/catch.
 */
@Suppress("LongParameterList") // one explicit chain contract; a config bag hides the wiring
fun <A> Kap<A>.withProviderResilience(
    timeout: Duration,
    attempts: Int,
    backoffBase: Duration,
    breaker: CircuitBreaker,
    translateFailure: (ProviderFailure) -> Throwable = { failure -> failure.cause },
    onRetry: suspend (attempt: Int, error: Throwable, nextDelay: Duration) -> Unit,
): Kap<A> {
    val schedule = {
        Schedule.times<Throwable>(RepeatCount(attempts - 1)) and
            Schedule.exponential<Throwable>(Delay(backoffBase)).jittered()
    }
    return timeoutAsFailure(Timeout(timeout))
        .retry(schedule, onRetry)
        .withCircuitBreaker(breaker)
        .recoverWith { error -> Kap.failed(translateFailure(classifyProviderFailure(error))) }
}
