package dev.lattenero.brain.embeddings

import kap.CircuitBreaker
import kap.Kap
import kap.evalGraph
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val LOGGER_NAME = "agent-brain.embed.resilient"
private const val RETRY_LOG = "embedding call retry {} in {} after {}: {}"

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
            .withProviderResilience(timeout, attempts, backoffBase, breaker) { attempt, error, delay ->
                log.warn(RETRY_LOG, attempt, delay, error.toString())
            }
            .evalGraph()

    companion object {
        val DEFAULT_BACKOFF_BASE = 200.milliseconds
    }
}
