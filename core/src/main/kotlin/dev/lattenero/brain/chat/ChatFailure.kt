package dev.lattenero.brain.chat

import kotlinx.coroutines.CancellationException
import java.util.Locale

/** Named failure-message templates shared by the eval and translation edges. */
const val CHAT_CALL_FAILED = "chat call failed: %s"
const val JUDGE_CALL_FAILED = "judge call failed: %s"

/**
 * The chat failure vocabulary: one ADT for chat calls at the edge, with a
 * total base case for unexpected throwables. Dispatch is the exhaustive
 * [fold] over the sealed cases.
 */
sealed interface ChatFailure {
    val cause: Throwable

    val reason: String get() = cause.message ?: cause.toString()

    fun <R> fold(
        provider: (Provider) -> R,
        unexpected: (Unexpected) -> R,
    ): R

    /** Formats one named template with this failure's [reason]. */
    fun text(template: String): String = template.format(Locale.ROOT, reason)

    /** The chat provider reported a domain failure ([ChatException]). */
    data class Provider(override val cause: ChatException) : ChatFailure {
        override fun <R> fold(
            provider: (Provider) -> R,
            unexpected: (Unexpected) -> R,
        ): R = provider(this)
    }

    /** Anything else: a bug stays a bug, carried through the base case. */
    data class Unexpected(override val cause: Throwable) : ChatFailure {
        override fun <R> fold(
            provider: (Provider) -> R,
            unexpected: (Unexpected) -> R,
        ): R = unexpected(this)
    }
}

/**
 * Pure classification at the chat edge: the one typed catch ladder (the
 * type-inspection gate forbids `is`/`as` over the foreign Throwable
 * hierarchy). Cancellation always propagates.
 */
@Suppress("TooGenericExceptionCaught")
fun classifyChatFailure(error: Throwable): ChatFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: ChatException) {
    ChatFailure.Provider(e)
} catch (e: Throwable) {
    ChatFailure.Unexpected(e)
}

/** The outcome of one chat call at the edge: the answer or the classified failure. */
sealed interface ChatCall<A> {
    fun <R> fold(answered: (A) -> R, failed: (ChatFailure) -> R): R

    data class Answered<A>(val value: A) : ChatCall<A> {
        override fun <R> fold(answered: (A) -> R, failed: (ChatFailure) -> R): R = answered(value)
    }

    data class Failed<A>(val failure: ChatFailure) : ChatCall<A> {
        override fun <R> fold(answered: (A) -> R, failed: (ChatFailure) -> R): R = failed(failure)
    }
}

/**
 * Runs one chat call at the edge: [ChatException] becomes a [ChatCall.Failed]
 * carrying [ChatFailure.Provider], any other non-cancellation throwable
 * rethrows its cause (a bug stays a bug), and cancellation propagates
 * untouched.
 */
@Suppress("TooGenericExceptionCaught") // edge classification: unexpected failures rethrow their cause
suspend fun <A> ChatProvider.call(block: suspend ChatProvider.() -> A): ChatCall<A> = try {
    ChatCall.Answered(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    classifyChatFailure(error).fold(
        provider = { ChatCall.Failed<A>(it) },
        unexpected = { throw it.cause },
    )
}
