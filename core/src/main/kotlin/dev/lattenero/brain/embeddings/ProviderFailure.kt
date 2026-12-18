package dev.lattenero.brain.embeddings

import kap.CircuitBreakerOpenException
import java.io.IOException

/**
 * The provider failure vocabulary: the single ADT the provider edges, the
 * resilience chain, the workers and the HTTP transport share. Every case
 * carries its [cause] and [reason]; dispatch is the exhaustive [fold] over the
 * sealed cases, never runtime type inspection.
 */
sealed interface ProviderFailure {
    val cause: Throwable

    val reason: String get() = cause.message ?: cause.toString()

    /** Exhaustive case fold: the only dispatch over provider failures. */
    fun <R> fold(
        timedOut: (TimedOut) -> R,
        transport: (Transport) -> R,
        breakerOpen: (BreakerOpen) -> R,
        delegate: (Delegate) -> R,
        unexpected: (Unexpected) -> R,
    ): R

    /** The provider did not answer inside the chain deadline. */
    data class TimedOut(override val cause: Throwable) : ProviderFailure {
        override fun <R> fold(
            timedOut: (TimedOut) -> R,
            transport: (Transport) -> R,
            breakerOpen: (BreakerOpen) -> R,
            delegate: (Delegate) -> R,
            unexpected: (Unexpected) -> R,
        ): R = timedOut(this)
    }

    /** The HTTP transport failed before a provider answer arrived. */
    data class Transport(override val cause: IOException) : ProviderFailure {
        override fun <R> fold(
            timedOut: (TimedOut) -> R,
            transport: (Transport) -> R,
            breakerOpen: (BreakerOpen) -> R,
            delegate: (Delegate) -> R,
            unexpected: (Unexpected) -> R,
        ): R = transport(this)
    }

    /** The circuit breaker rejected the call while Open or HalfOpen. */
    data class BreakerOpen(override val cause: CircuitBreakerOpenException) : ProviderFailure {
        override fun <R> fold(
            timedOut: (TimedOut) -> R,
            transport: (Transport) -> R,
            breakerOpen: (BreakerOpen) -> R,
            delegate: (Delegate) -> R,
            unexpected: (Unexpected) -> R,
        ): R = breakerOpen(this)
    }

    /** The provider answered with its own domain failure (HTTP, key, shape). */
    data class Delegate(override val cause: ProviderException) : ProviderFailure {
        override fun <R> fold(
            timedOut: (TimedOut) -> R,
            transport: (Transport) -> R,
            breakerOpen: (BreakerOpen) -> R,
            delegate: (Delegate) -> R,
            unexpected: (Unexpected) -> R,
        ): R = delegate(this)
    }

    /** Anything else: a bug stays a bug, carried through the base case. */
    data class Unexpected(override val cause: Throwable) : ProviderFailure {
        override fun <R> fold(
            timedOut: (TimedOut) -> R,
            transport: (Transport) -> R,
            breakerOpen: (BreakerOpen) -> R,
            delegate: (Delegate) -> R,
            unexpected: (Unexpected) -> R,
        ): R = unexpected(this)
    }
}

/**
 * Base-case fold: every case routes to the generic [base] handler unless a
 * named override is supplied. Still funnels through the exhaustive [fold], so
 * adding a case breaks compilation here once and the base case is chosen
 * explicitly.
 */
fun <R> ProviderFailure.foldDefault(
    base: (ProviderFailure) -> R,
    timedOut: (ProviderFailure.TimedOut) -> R = base,
    transport: (ProviderFailure.Transport) -> R = base,
    breakerOpen: (ProviderFailure.BreakerOpen) -> R = base,
    delegate: (ProviderFailure.Delegate) -> R = base,
): R = fold(
    timedOut = timedOut,
    transport = transport,
    breakerOpen = breakerOpen,
    delegate = delegate,
    unexpected = base,
)

/**
 * The retry decision at the provider boundary: a timeout, transport failure or
 * open breaker may succeed on a later pass; a delegate carries its own
 * transient flag; an unexpected bug is never retried.
 */
val ProviderFailure.isTransient: Boolean
    get() = foldDefault(
        base = { false },
        timedOut = { true },
        transport = { true },
        breakerOpen = { true },
        delegate = { it.cause.transient },
    )

/** True only when the provider call crossed its deadline (the cause carries provider-level timeouts too). */
val ProviderFailure.isTimeout: Boolean
    get() = foldDefault(base = { false }, timedOut = { true })
