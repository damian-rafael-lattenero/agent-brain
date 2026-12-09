package dev.lattenero.brain.rag

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The provenance of one trained artifact: enough to reproduce and audit it. */
@Serializable
data class RankerReceipt(
    val featureNames: List<String>,
    val trainingGroups: Int,
    val validationGroups: Int,
    val validationAccuracy: Double,
    val epochs: Int,
    val learningRate: Double,
    val l2: Double,
    val sourceReports: List<String>,
)

/** A versioned coefficient vector; no score is meaningful without its feature order. */
@Serializable
data class RankerModel(
    val version: String,
    val weights: List<RankerWeight>,
    val receipt: RankerReceipt,
)

/** Loading a model is a value: absent or malformed JSON is an explicit fallback, never a crash. */
sealed interface RankerLoad {
    fun <R> fold(loaded: (RankerModel) -> R, rejected: (String) -> R): R

    data class Loaded(val model: RankerModel) : RankerLoad {
        override fun <R> fold(loaded: (RankerModel) -> R, rejected: (String) -> R): R = loaded(model)
    }

    data class Rejected(val reason: String) : RankerLoad {
        override fun <R> fold(loaded: (RankerModel) -> R, rejected: (String) -> R): R = rejected(reason)
    }
}

/**
 * The learned listwise winner. It consumes only the bounded normalized
 * features both the reports and the live path can produce; the existing
 * winner-membership guard still bounds how much its choice may change top-5.
 */
object ListwiseRanker {
    const val RESOURCE = "rag/listwise-ranker.json"

    private val json = Json { ignoreUnknownKeys = true }

    fun score(model: RankerModel, features: RankerFeatures): Double =
        model.weights.zip(features.values()).sumOf { (weight, feature) -> weight * feature }

    /** The highest learned score; an exact tie keeps the listwise model's earlier candidate. */
    fun choose(model: RankerModel, query: String, ordered: List<Hit>, fused: List<Hit>): Hit? =
        ordered.mapIndexed { index, hit ->
            val fusedRank = fused.indexOfFirst { it.uri == hit.uri }.takeIf { it >= 0 }?.plus(1) ?: index + 1
            RankedCandidate(hit, score(model, RankerFeatureExtractor.of(query, hit, fusedRank)))
        }.reduceOrNull { best, next -> if (next.score > best.score) next else best }?.hit

    fun parse(text: String): RankerLoad = runCatching {
        json.decodeFromString(RankerModel.serializer(), text)
    }.fold(
        onSuccess = { validate(it) },
        onFailure = { RankerLoad.Rejected("invalid ranker JSON: ${it.message}") },
    )

    fun loadResource(): RankerLoad {
        val text = ClassLoader.getSystemClassLoader().getResourceAsStream(RESOURCE)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: return RankerLoad.Rejected("missing ranker resource: $RESOURCE")
        return parse(text)
    }

    private fun validate(model: RankerModel): RankerLoad {
        val names = model.receipt.featureNames
        return when {
            names != RankerFeatures.NAMES ->
                RankerLoad.Rejected("ranker feature order differs: $names")
            model.weights.size != names.size ->
                RankerLoad.Rejected("ranker has ${model.weights.size} weights for ${names.size} features")
            model.weights.any { !it.isFinite() } ->
                RankerLoad.Rejected("ranker carries a non-finite weight")
            else -> RankerLoad.Loaded(model)
        }
    }

    private data class RankedCandidate(val hit: Hit, val score: Double)
}
