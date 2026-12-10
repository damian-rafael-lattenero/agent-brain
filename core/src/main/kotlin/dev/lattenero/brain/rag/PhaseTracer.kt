package dev.lattenero.brain.rag

import kap.Kap
import kap.OperationName
import kap.traced
import kotlin.time.Duration

/** The three lifecycle facts this service measures, with no event hierarchy to inspect. */
interface PhaseTracer {
    fun onStart(name: String)
    fun onSuccess(name: String, duration: Duration)
    fun onFailure(name: String, duration: Duration, error: Throwable)
}

/**
 * Kap's own callback overload, adapted to [PhaseTracer]; no runtime type branch.
 * The phase constant enters kap's typed [OperationName] here — the ONE boundary
 * where the phase identity crosses from this service's naming into kap's.
 */
fun <A> Kap<A>.traced(name: String, tracer: PhaseTracer): Kap<A> =
    traced(
        name = OperationName(name),
        onStart = { operation -> tracer.onStart(operation.value) },
        onSuccess = { operation, duration -> tracer.onSuccess(operation.value, duration) },
        onError = { operation, duration, error -> tracer.onFailure(operation.value, duration, error) },
    )
