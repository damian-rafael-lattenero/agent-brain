package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.CircuitBreakerOpenException
import kap.Kap
import kap.KapTimeoutException
import kap.evalGraph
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
        try {
            Kap { delegate.embed(texts) }
                .withProviderResilience(timeout, attempts, backoffBase, breaker) { attempt, error, delay ->
                    log.warn(RETRY_LOG, attempt, delay, error.toString())
                }
                .evalGraph()
        } catch (e: KapTimeoutException) {
            // The chain's timeout is a kap failure, not a ProviderException:
            // read-path callers (CLI, HTTP, MCP) speak ProviderException, so
            // the boundary translates it (measured 16/12: the sentinel's rag
            // check reported only the stack frame `Main.kt:190`).
            throw ProviderUnavailable(TIMEOUT_MESSAGE.format(Locale.ROOT, timeout, attempts), e)
        } catch (e: CircuitBreakerOpenException) {
            throw ProviderException(BREAKER_MESSAGE.format(Locale.ROOT, e.message), e, transient = true)
        }

    companion object {
        val DEFAULT_BACKOFF_BASE = 200.milliseconds
    }
}
