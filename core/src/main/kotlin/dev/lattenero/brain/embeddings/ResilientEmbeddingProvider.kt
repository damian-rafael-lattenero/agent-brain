package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.Kap
import kap.Ref
import kap.SyncCell
import kap.catchingResult
import kap.evalGraph
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private const val LOGGER_NAME = "agent-brain.embed.resilient"
private const val RETRY_LOG = "embedding call retry {} in {} after {}: {}"
private const val TIMEOUT_MESSAGE = "embedding provider timed out after %s (%d attempt(s))"
private const val BREAKER_MESSAGE = "embedding circuit breaker rejected the call: %s"

private val log = LoggerFactory.getLogger(LOGGER_NAME)

/**
 * Denotes: the SAME embedding provider, with every call wearing the fleet's
 * ONE provider-resilience chain (timeout -> jittered retry -> circuit
 * breaker), so a transient remote failure is retried INSIDE the call before a
 * read path can report it as a capability outage.
 *
 * Why it exists: the ingest pipeline always wore the chain, but the two read
 * paths (`agent-brain query`, `memory search`) called the provider raw.
 * Measured 2026-12-12: the OpenCode embedding endpoint answered 429
 * "inference service is overloaded" in bursts (12:42, 15:52-16:03), and the
 * sentinel's rag/memory layers flapped down for one pass each time — a flap
 * Telegram cannot tell apart from a real outage. The ingest pipeline keeps
 * its own chain and receives the RAW provider, so no call wears it twice.
 */
@Suppress("LongParameterList") // one explicit dependency contract; timeSource keeps metrics tests deterministic
class ResilientEmbeddingProvider(
    private val delegate: EmbeddingProvider,
    private val timeout: Duration,
    private val breaker: CircuitBreaker,
    private val attempts: Int = ProviderResilience.DEFAULT_ATTEMPTS,
    private val backoffBase: Duration = DEFAULT_BACKOFF_BASE,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : EmbeddingProvider by delegate {
    private val readStats: SyncCell<EmbedReadWindow> = Ref.sync(EmbedReadWindow())

    override suspend fun embed(texts: List<String>): List<FloatArray> {
        val mark = timeSource.markNow()
        val outcome = catchingResult {
            Kap { delegate.embed(texts) }
                .withProviderResilience(
                    timeout,
                    attempts,
                    backoffBase,
                    breaker,
                    translateFailure = readFailure(timeout, attempts),
                ) { attempt, error, delay ->
                    log.warn(RETRY_LOG, attempt, delay, error.toString())
                }
                .evalGraph()
        }
        val durationMs = mark.elapsedNow().inWholeMilliseconds
        return outcome.fold(
            onSuccess = { vectors ->
                readStats.update { it.record(durationMs, failed = false, timedOut = false) }
                vectors
            },
            onFailure = { error ->
                val timedOut = classifyProviderFailure(error.cause ?: error).isTimeout
                readStats.update { it.record(durationMs, failed = true, timedOut = timedOut) }
                throw error
            },
        )
    }

    /** The read-path embedding stats as one immutable snapshot. */
    fun stats(): EmbedReadMetrics = readStats.get().snapshot()

    companion object {
        val DEFAULT_BACKOFF_BASE = 200.milliseconds
    }
}

/**
 * Pure failure mapper at the read-path boundary: folds the shared
 * [ProviderFailure] ADT into the read path's [ProviderException] vocabulary.
 * A chain timeout becomes [ProviderUnavailable], a transport failure its
 * provider-unavailable reason, an open/half-open breaker a transient
 * [ProviderException], and delegate/unexpected failures keep their cause
 * unchanged (a bug stays a bug).
 */
private fun readFailure(timeout: Duration, attempts: Int): (ProviderFailure) -> Throwable =
    { failure ->
        failure.foldDefault(
            base = { it.cause },
            timedOut = {
                ProviderUnavailable(TIMEOUT_MESSAGE.format(Locale.ROOT, timeout, attempts), it.cause)
            },
            transport = { ProviderUnavailable(it.reason, it.cause) },
            breakerOpen = {
                ProviderException(BREAKER_MESSAGE.format(Locale.ROOT, it.cause.message), it.cause, transient = true)
            },
        )
    }
