package dev.lattenero.brain.mcp

import kotlin.time.Duration

/**
 * The tool-call failure's kind — the total ADT every edge fills with a value.
 * Each variant renders its own envelope, so consumers dispatch through the
 * variant operation and never inspect the runtime type.
 */
internal sealed interface ToolFailure {
    fun toEnvelope(spec: ToolSpec, trace: String): Envelope.Err

    /** The request's own shape was wrong before the brain was touched. */
    data class Invalid(val message: String?) : ToolFailure {
        override fun toEnvelope(spec: ToolSpec, trace: String): Envelope.Err =
            Envelope.Err(
                Envelope.KIND_INVALID_INPUT, message ?: "invalid arguments",
                spec.nextStep, trace, spec.version,
            )
    }

    /** The brain is unreachable or its transport errored. */
    data class Unavailable(val message: String) : ToolFailure {
        override fun toEnvelope(spec: ToolSpec, trace: String): Envelope.Err =
            Envelope.Err(Envelope.KIND_UNAVAILABLE, message, spec.nextStep, trace, spec.version)
    }

    /** The brain's answer outran the timeout. */
    data class TimedOut(val duration: Duration) : ToolFailure {
        override fun toEnvelope(spec: ToolSpec, trace: String): Envelope.Err =
            Envelope.Err(
                Envelope.KIND_UNAVAILABLE, "the brain's HTTP API timed out after $duration",
                spec.nextStep, trace, spec.version,
            )
    }

    /** Anything else — named, logged, never swallowed. */
    data class Internal(val cause: Throwable) : ToolFailure {
        override fun toEnvelope(spec: ToolSpec, trace: String): Envelope.Err =
            Envelope.Err(
                Envelope.KIND_INTERNAL, cause.message ?: "unexpected tool failure",
                spec.nextStep, trace, spec.version,
            )
    }
}
