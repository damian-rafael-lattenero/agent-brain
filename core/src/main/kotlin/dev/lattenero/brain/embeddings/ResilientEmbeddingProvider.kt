package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.CircuitBreakerOpenException
import kap.Kap
import kap.KapTimeoutException
import kap.evalGraph
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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
class ResilientEmbeddingProvider(
    private val delegate: EmbeddingProvider,
    private val timeout: Duration,
    private val breaker: CircuitBreaker,
    private val attempts: Int = ProviderResilience.DEFAULT_ATTEMPTS,
    private val backoffBase: Duration = DEFAULT_BACKOFF_BASE,
) : EmbeddingProvider by delegate {

    override suspend fun embed(texts: List<String>): List<FloatArray> =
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

    companion object {
        val DEFAULT_BACKOFF_BASE = 200.milliseconds
    }
}

/**
 * Pure failure vocabulary at the read-path boundary: the chain's kap timeout
 * becomes [ProviderUnavailable], an open/half-open breaker a transient
 * [ProviderException], a delegate [ProviderException] keeps its type, and any
 * other throwable passes unchanged (a bug stays a bug). The typed catch ladder
 * is the classifier arm because TypeInspectionGate forbids `is`/`as` over the
 * foreign Throwable hierarchy; the mapper is a pure value-to-value function
 * applied inside the graph.
 */
@Suppress("TooGenericExceptionCaught")
private fun readFailure(timeout: Duration, attempts: Int): (Throwable) -> Throwable =
    { error ->
        try {
            throw error
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: KapTimeoutException) {
            ProviderUnavailable(TIMEOUT_MESSAGE.format(Locale.ROOT, timeout, attempts), e)
        } catch (e: CircuitBreakerOpenException) {
            ProviderException(BREAKER_MESSAGE.format(Locale.ROOT, e.message), e, transient = true)
        } catch (e: ProviderException) {
            e
        } catch (e: Throwable) {
            e
        }
    }
