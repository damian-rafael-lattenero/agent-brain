package dev.lattenero.brain

import kap.ProcessExhaustedException
import kap.ProcessStoppedException
import kotlinx.coroutines.CancellationException

/** Why a supervised child process ended; cancellation propagates before classification. */
sealed interface ProcessFailure {
    val cause: Throwable

    fun <R> fold(
        exhausted: (Exhausted) -> R,
        stopped: (Stopped) -> R,
        unexpected: (Unexpected) -> R,
    ): R

    data class Exhausted(override val cause: ProcessExhaustedException) : ProcessFailure {
        override fun <R> fold(
            exhausted: (Exhausted) -> R,
            stopped: (Stopped) -> R,
            unexpected: (Unexpected) -> R,
        ): R = exhausted(this)
    }

    data class Stopped(override val cause: ProcessStoppedException) : ProcessFailure {
        override fun <R> fold(
            exhausted: (Exhausted) -> R,
            stopped: (Stopped) -> R,
            unexpected: (Unexpected) -> R,
        ): R = stopped(this)
    }

    data class Unexpected(override val cause: Throwable) : ProcessFailure {
        override fun <R> fold(
            exhausted: (Exhausted) -> R,
            stopped: (Stopped) -> R,
            unexpected: (Unexpected) -> R,
        ): R = unexpected(this)
    }
}

/** The one typed catch ladder at the supervised-process edge; cancellation propagates. */
@Suppress("TooGenericExceptionCaught")
fun classifyProcessFailure(error: Throwable): ProcessFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: ProcessExhaustedException) {
    ProcessFailure.Exhausted(e)
} catch (e: ProcessStoppedException) {
    ProcessFailure.Stopped(e)
} catch (e: Throwable) {
    ProcessFailure.Unexpected(e)
}
