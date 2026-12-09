package dev.lattenero.brain.rag

/** One bounded ranking signal; every value is normalized to [0, 1]. */
typealias RankFeature = Double

/** One learned coefficient for a [RankFeature]. */
typealias RankerWeight = Double

/**
 * The signals a candidate carries into the learned listwise ranker. Every
 * value is inverse-rank normalized or a bounded overlap fraction, so a raw
 * corpus size or score scale never changes a coefficient's meaning.
 */
data class RankerFeatures(
    val fused: RankFeature,
    val leg: RankFeature,
    val vector: RankFeature,
    val text: RankFeature,
    val uriTerms: RankFeature,
    val exact: RankFeature,
) {
    fun values(): List<RankFeature> = listOf(fused, leg, vector, text, uriTerms, exact)

    companion object {
        val NAMES: List<String> = listOf("fused", "leg", "vector", "text", "uriTerms", "exact")
    }
}

/** The one projection from query/candidate evidence to ranker features. */
internal object RankerFeatureExtractor {
    fun of(
        query: String,
        uri: String,
        fusedRank: Int,
        legRank: Int?,
        vectorRank: Int?,
        textRank: Int?,
    ): RankerFeatures {
        val terms = relaxedTerms(query)
        val exactTerms = ExactQueryTerms.of(query)
        return RankerFeatures(
            fused = inverse(fusedRank) ?: 0.0,
            leg = inverse(legRank) ?: 0.0,
            vector = inverse(vectorRank) ?: 0.0,
            text = inverse(textRank) ?: 0.0,
            uriTerms = fraction(lexicalCoverage(uri, terms), terms.size),
            exact = fraction(ExactQueryTerms.score(exactTerms, "", uri), exactTerms.size),
        )
    }

    fun of(query: String, hit: Hit, fusedRank: Int): RankerFeatures = of(
        query = query,
        uri = hit.uri,
        fusedRank = fusedRank,
        legRank = minOfNullable(hit.vectorRank, hit.textRank),
        vectorRank = hit.vectorRank,
        textRank = hit.textRank,
    )

    private fun inverse(rank: Int?): RankFeature? =
        rank?.takeIf { it > 0 }?.let { 1.0 / (1.0 + it) }

    private fun fraction(part: Int, whole: Int): RankFeature =
        if (whole <= 0) 0.0 else part.toDouble() / whole

    private fun minOfNullable(first: Int?, second: Int?): Int? = when {
        first == null -> second
        second == null -> first
        else -> minOf(first, second)
    }
}
