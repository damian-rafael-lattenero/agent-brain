package dev.lattenero.brain.rag

/**
 * Service-wide retrieval knobs as one validated value, rather than a growing
 * constructor list. Per-request choices still live in [QueryRequest].
 */
data class RetrievalPolicy(
    /** The OR-lexeme chunk leg on every query; production measured +5 canonical targets. */
    val relaxedByDefault: Boolean = false,
    /** Chunks each leg may propose before selection; zero ties retrieval depth to public k. */
    val legDepth: LegDepth = 0,
    /** Independent base legs may retrieve together, bounded by this value. */
    val legConcurrency: LegConcurrency = 2,
) {
    init {
        require(legDepth >= 0) { "leg depth must not be negative, got $legDepth" }
        require(legConcurrency > 0) { "leg concurrency must be positive, got $legConcurrency" }
    }
}
