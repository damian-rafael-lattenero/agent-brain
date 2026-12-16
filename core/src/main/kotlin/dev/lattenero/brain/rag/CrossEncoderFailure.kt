package dev.lattenero.brain.rag

import ai.djl.ModelException
import ai.djl.translate.TranslateException
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** DJL adapter failures split into inference, model load, and an unexplained bug. */
sealed interface CrossEncoderFailure {
    val cause: Throwable

    fun <R> fold(
        inference: (Inference) -> R,
        load: (Load) -> R,
        unexpected: (Unexpected) -> R,
    ): R

    data class Inference(override val cause: TranslateException) : CrossEncoderFailure {
        override fun <R> fold(
            inference: (Inference) -> R,
            load: (Load) -> R,
            unexpected: (Unexpected) -> R,
        ): R = inference(this)
    }

    data class Load(override val cause: Exception) : CrossEncoderFailure {
        override fun <R> fold(
            inference: (Inference) -> R,
            load: (Load) -> R,
            unexpected: (Unexpected) -> R,
        ): R = load(this)
    }

    data class Unexpected(override val cause: Throwable) : CrossEncoderFailure {
        override fun <R> fold(
            inference: (Inference) -> R,
            load: (Load) -> R,
            unexpected: (Unexpected) -> R,
        ): R = unexpected(this)
    }
}

/** The one typed catch ladder at the DJL adapter edge; cancellation propagates. */
@Suppress("TooGenericExceptionCaught")
fun classifyCrossEncoderFailure(error: Throwable): CrossEncoderFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: TranslateException) {
    CrossEncoderFailure.Inference(e)
} catch (e: IOException) {
    CrossEncoderFailure.Load(e)
} catch (e: ModelException) {
    CrossEncoderFailure.Load(e)
} catch (e: Throwable) {
    CrossEncoderFailure.Unexpected(e)
}
