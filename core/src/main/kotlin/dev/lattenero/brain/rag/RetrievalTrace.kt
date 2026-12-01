package dev.lattenero.brain.rag

import kotlinx.serialization.Serializable

/**
 * One hit as a trace records it: identity, final leg rank and the two store
 * leg ranks that produced it. `vectorRank`/`textRank` null means that store
 * leg did not propose the chunk; both null is an FTS/vector disagreement worth
 * seeing.
 */
@Serializable
data class TracedHit(
    val chunkId: Long,
    val uri: String,
    val rank: Int,
    val vectorRank: Int? = null,
    val textRank: Int? = null,
) {
    companion object {
        fun of(hits: List<Hit>): List<TracedHit> =
            hits.mapIndexed { index, hit ->
                TracedHit(hit.chunkId, hit.uri, index + 1, hit.vectorRank, hit.textRank)
            }
    }
}

/** One retrieval leg and its ranked candidates, labelled with where the leg came from. */
@Serializable
data class LegTrace(
    val role: QueryExpansion.LegRole,
    val text: String,
    val hits: List<TracedHit>,
)

/**
 * The retrieval pipeline as a value: every leg, the fused order, whether the
 * reranker actually ran, and the final top-k. Eval uses it to say WHERE the
 * expected evidence was lost instead of only that the final rank missed.
 * The public HTTP/MCP response stays untouched.
 */
@Serializable
data class RetrievalTrace(
    val legs: List<LegTrace>,
    val fused: List<TracedHit>,
    val rerankRequested: Boolean,
    val reranked: Boolean,
    val final: List<TracedHit>,
) {
    /** Best candidate rank of an expected URI suffix across every leg, or null if absent. */
    fun bestLegRank(uriSuffix: String): Int? = legs
        .asSequence()
        .flatMap { it.hits.asSequence() }
        .filter { it.uri.endsWith(uriSuffix) }
        .minOfOrNull { it.rank }

    /** Fused rank of an expected URI suffix before the optional reranker. */
    fun fusedRank(uriSuffix: String): Int? =
        fused.firstOrNull { it.uri.endsWith(uriSuffix) }?.rank

    /** Final rank after the optional reranker. */
    fun finalRank(uriSuffix: String): Int? =
        final.firstOrNull { it.uri.endsWith(uriSuffix) }?.rank
}

/** The public response plus its internal trace: `query` projects the response, eval keeps both. */
data class QueryExecution(val response: QueryResponse, val trace: RetrievalTrace)
