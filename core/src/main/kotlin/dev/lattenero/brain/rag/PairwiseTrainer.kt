package dev.lattenero.brain.rag

/** The canonical URI that owns every pair from one retrieval group. */
typealias RankingGroupKey = String

/** One curated positive/hard-negative comparison, grouped by the positive document. */
data class RankingPair(
    val groupUri: RankingGroupKey,
    val positive: RankerFeatures,
    val negative: RankerFeatures,
)

/** A deterministic, URI-disjoint train/validation split. */
data class RankingSplit(
    val training: List<RankingPair>,
    val validation: List<RankingPair>,
)

/**
 * Pairwise logistic ranker: each comparison asks the positive feature vector
 * to outscore the hard negative. Training is a fixed-epoch fold with L2
 * regularization, so the artifact is reproducible byte for byte.
 */
object PairwiseTrainer {
    const val EPOCHS = 400
    const val LEARNING_RATE = 0.2
    const val L2 = 0.01
    const val VALIDATION_BUCKETS = 5
    const val VALIDATION_BUCKET = 4
    private const val HASH_PREFIX_CHARS = 2
    private const val HASH_RADIX = 16

    fun split(pairs: List<RankingPair>): RankingSplit {
        val (validation, training) = pairs.partition { pair ->
            val bucket = Corpus.sha256(pair.groupUri)
                .take(HASH_PREFIX_CHARS)
                .toInt(HASH_RADIX) % VALIDATION_BUCKETS
            bucket == VALIDATION_BUCKET
        }
        return RankingSplit(training, validation)
    }

    fun train(pairs: List<RankingPair>, sourceReports: List<String>): RankerModel {
        require(pairs.isNotEmpty()) { "pairwise training needs at least one pair" }
        val split = split(pairs)
        val weights = fit(split.training)
        return RankerModel(
            version = "listwise-pairwise-1",
            weights = weights,
            receipt = RankerReceipt(
                featureNames = RankerFeatures.NAMES,
                trainingGroups = split.training.map { it.groupUri }.distinct().size,
                validationGroups = split.validation.map { it.groupUri }.distinct().size,
                validationAccuracy = accuracy(weights, split.validation),
                epochs = EPOCHS,
                learningRate = LEARNING_RATE,
                l2 = L2,
                sourceReports = sourceReports,
            ),
        )
    }

    private fun fit(pairs: List<RankingPair>): List<RankerWeight> =
        (1..EPOCHS).fold(List(RankerFeatures.NAMES.size) { 0.0 }) { weights, _ ->
            val gradients = List(weights.size) { index ->
                val data = pairs.sumOf { pair ->
                    val positive = pair.positive.values()
                    val negative = pair.negative.values()
                    val difference = positive.zip(negative) { p, n -> p - n }
                    val probability = sigmoid(dot(weights, difference))
                    (probability - 1.0) * difference[index]
                } / pairs.size
                data + L2 * weights[index]
            }
            weights.zip(gradients) { weight, gradient -> weight - LEARNING_RATE * gradient }
        }

    private fun accuracy(weights: List<RankerWeight>, pairs: List<RankingPair>): Double =
        if (pairs.isEmpty()) {
            0.0
        } else {
            pairs.count { pair ->
                dot(weights, pair.positive.values()) > dot(weights, pair.negative.values())
            }.toDouble() / pairs.size
        }

    private fun dot(weights: List<RankerWeight>, features: List<RankFeature>): Double =
        weights.zip(features).sumOf { (weight, feature) -> weight * feature }

    private fun sigmoid(value: Double): Double = 1.0 / (1.0 + kotlin.math.exp(-value))
}
