package dev.lattenero.brain.http

import dev.lattenero.brain.embeddings.ProviderException
import dev.lattenero.brain.embeddings.ProviderFailure
import kotlinx.coroutines.CancellationException

/**
 * The HTTP boundary's failure vocabulary: a bad request, a provider outage,
 * or an unexpected failure that must propagate. Dispatch is the exhaustive
 * [fold] over these cases, never runtime type inspection.
 */
sealed interface ApiError {
    val reason: String?

    fun <R> fold(
        badRequest: (BadRequest) -> R,
        unavailable: (Unavailable) -> R,
        unexpected: (Unexpected) -> R,
        fatal: (Fatal) -> R,
    ): R

    /** Request validation or decode failure: answer 400. */
    data class BadRequest(override val reason: String?) : ApiError {
        override fun <R> fold(
            badRequest: (BadRequest) -> R,
            unavailable: (Unavailable) -> R,
            unexpected: (Unexpected) -> R,
            fatal: (Fatal) -> R,
        ): R = badRequest(this)
    }

    /** Provider outage: answer 503 instead of an unhandled 500. */
    data class Unavailable(val failure: ProviderFailure) : ApiError {
        override val reason: String? get() = failure.reason

        override fun <R> fold(
            badRequest: (BadRequest) -> R,
            unavailable: (Unavailable) -> R,
            unexpected: (Unexpected) -> R,
            fatal: (Fatal) -> R,
        ): R = unavailable(this)
    }

    /** A non-domain exception: route helpers rethrow it unchanged. */
    data class Unexpected(val cause: Exception) : ApiError {
        override val reason: String? get() = cause.message

        override fun <R> fold(
            badRequest: (BadRequest) -> R,
            unavailable: (Unavailable) -> R,
            unexpected: (Unexpected) -> R,
            fatal: (Fatal) -> R,
        ): R = unexpected(this)
    }

    /** A JVM-level failure: rethrow untouched, never a request error. */
    data class Fatal(val cause: Throwable) : ApiError {
        override val reason: String? get() = cause.message

        override fun <R> fold(
            badRequest: (BadRequest) -> R,
            unavailable: (Unavailable) -> R,
            unexpected: (Unexpected) -> R,
            fatal: (Fatal) -> R,
        ): R = fatal(this)
    }
}

/**
 * Pure classification at the HTTP boundary: the one typed catch ladder (the
 * type-inspection gate forbids `is`/`as` over the foreign Throwable
 * hierarchy). Cancellation always propagates.
 */
@Suppress("TooGenericExceptionCaught")
fun classifyApiError(error: Throwable): ApiError = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: ProviderException) {
    ApiError.Unavailable(ProviderFailure.Delegate(e))
} catch (e: IllegalArgumentException) {
    ApiError.BadRequest(e.message)
} catch (e: Exception) {
    ApiError.Unexpected(e)
} catch (e: Throwable) {
    ApiError.Fatal(e)
}

/** Rethrows one API failure untouched, outside the dispatch tables. */
internal fun rethrowApiFailure(cause: Throwable): Nothing = throw cause
