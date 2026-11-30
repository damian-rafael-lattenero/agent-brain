package dev.lattenero.brain.mcp

import kap.KapTimeoutException
import org.slf4j.LoggerFactory
import kotlin.time.Duration

/** The tool-call failure's kind — the total ADT `recoverKinds` fills (kap 5.6.0). */
internal sealed interface ToolFailure {
    /** The request's own shape was wrong before the brain was touched. */
    data class Invalid(val message: String?) : ToolFailure

    /** The brain is unreachable or its transport errored. */
    data class Unavailable(val message: String) : ToolFailure

    /** The brain's answer outran the timeout. */
    data class TimedOut(val duration: Duration) : ToolFailure

    /** Anything else — named, logged, never swallowed. */
    data class Internal(val cause: Throwable) : ToolFailure
}

private val log = LoggerFactory.getLogger("agent-brain.mcp")

/**
 * The TOTAL classifier: every non-cancellation failure lands in a kind —
 * an unclassified failure cannot exist, and cancellation rethrows by the
 * [recoverKinds] law, never reaching the classifier.
 */
internal fun classifyToolFailure(spec: ToolSpec): (Throwable) -> ToolFailure = { e ->
    when (e) {
        is IllegalArgumentException -> ToolFailure.Invalid(e.message ?: "invalid arguments")
        is java.net.ConnectException ->
            ToolFailure.Unavailable("the brain's HTTP API is not reachable (is `agent-brain serve` up?)")
        is java.io.IOException -> ToolFailure.Unavailable("the brain's HTTP API failed: ${e.message}")
        is KapTimeoutException -> ToolFailure.TimedOut(e.duration)
        else -> {
            log.warn("tool {} failed: {}: {}", spec.name, e::class.simpleName, e.message)
            ToolFailure.Internal(e)
        }
    }
}
