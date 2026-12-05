package dev.lattenero.brain.rag

import kap.Kap
import kap.traced
import kotlin.time.Duration

/** The three lifecycle facts this service measures, with no event hierarchy to inspect. */
interface PhaseTracer {
    fun onStart(name: String)
    fun onSuccess(name: String, duration: Duration)
    fun onFailure(name: String, duration: Duration, error: Throwable)
}

/** Kap's own callback overload, adapted to [PhaseTracer]; no runtime type branch. */
fun <A> Kap<A>.traced(name: String, tracer: PhaseTracer): Kap<A> =
    traced(
        name = name,
        onStart = tracer::onStart,
        onSuccess = tracer::onSuccess,
        onError = tracer::onFailure,
    )
