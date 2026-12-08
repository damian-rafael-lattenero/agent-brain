package dev.lattenero.brain.rag

/**
 * A pointwise (query, passage) scorer: one relevance score per passage, in the
 * caller's order. The model call is an edge; the ordering law in
 * [CrossEncoderRerank] is pure and total.
 */
interface CrossEncoder {
    suspend fun score(query: String, passages: List<String>): List<Double>
}

/** The inference edge failed; retrieval keeps its previous order and says so. */
class CrossEncoderException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * The model's scores → the selected hits: highest score first (ties keep the
 * fused order), then the same per-document diversity law the fused selection
 * uses. A cross-encoder ranks a WIDER pool than it returns, so membership
 * beyond k changes by design — the law that survives is the diversity cap,
 * never a duplicated document crowding out a second answer.
 */
object CrossEncoderRerank {
    fun select(hits: List<Hit>, scores: List<Double>, k: Int): List<Hit> {
        require(hits.size == scores.size) {
            "one score per hit required: ${hits.size} hits, ${scores.size} scores"
        }
        require(k > 0) { "k must be positive, got $k" }
        val ordered = hits.zip(scores).sortedByDescending { it.second }.map { it.first }
        return selectDiverse(ordered, k)
    }
}
