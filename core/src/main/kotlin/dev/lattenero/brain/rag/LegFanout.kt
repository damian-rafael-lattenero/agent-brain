package dev.lattenero.brain.rag

import kap.Concurrency
import kap.Kap
import kap.evalGraph
import kap.traverse

/** The effectful edge for one query text, injectable without a database or provider. */
internal typealias RetrieveLeg = suspend (QueryExpansion.LegRole, String) -> RetrievedLegs

/**
 * Base query texts retrieve independently, with an explicit concurrency bound.
 * KAP returns results in request order, not completion order: trace order,
 * first-wins hit metadata, RRF summation order and the coverage prefix stay
 * exactly those of the old sequential fan-out. A failed base leg propagates;
 * there is deliberately no settled recovery at this level.
 */
internal suspend fun retrieveBaseLegs(
    legs: QueryExpansion.Legs,
    concurrency: LegConcurrency,
    retrieve: RetrieveLeg,
): RetrievedLegs {
    require(concurrency > 0) { "leg concurrency must be positive, got $concurrency" }
    return (listOf(legs.primary) + legs.extras)
        .withIndex()
        .toList()
        .traverse(Concurrency(concurrency)) { request ->
            Kap { retrieve(legs.roleAt(request.index), request.value) }
        }
        .evalGraph()
        .flatten()
}
