package dev.lattenero.brain.rag

import dev.lattenero.brain.eval.CaseResult
import dev.lattenero.brain.eval.EvalReport
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/** The pair set one training run extracted, with its source receipt. */
data class RankerDataset(
    val pairs: List<RankingPair>,
    val sourceReports: List<String>,
)

/**
 * Spent reports already contain the one comparison a pairwise ranker needs:
 * the expected document and the incorrect winner that displaced it. The
 * positive must be in the report's fused window and the negative must still
 * be a different document; everything else is skipped rather than guessed.
 * Dev-120 and the untouched verifier are excluded by caller input.
 */
object RankerDatasetReader {
    private const val MAX_EASY_NEGATIVES = 3
    private val json = Json { ignoreUnknownKeys = true }

    fun fromReports(paths: List<Path>): RankerDataset {
        val reports = paths.map { path ->
            json.decodeFromString(EvalReport.serializer(), Files.readString(path))
        }
        return fromParsed(reports, paths.map { it.fileName.toString() })
    }

    internal fun fromParsed(reports: List<EvalReport>, sourceReports: List<String>): RankerDataset {
        val pairs = reports.flatMap { report -> report.cases.flatMap { pairs(it) } }
            .distinctBy { Triple(it.groupUri, it.positive.values(), it.negative.values()) }
        return RankerDataset(pairs, sourceReports)
    }

    private data class PairInput(
        val query: String?,
        val expected: String?,
        val top: String?,
        val trace: RetrievalTrace?,
    ) {
        fun complete(): Boolean = listOf(query, expected, top, trace).all { it != null }
    }

    private fun pairs(case: CaseResult): List<RankingPair> =
        PairInput(case.question, case.expectedUri, case.topUri, case.trace)
            .takeIf { it.complete() }
            ?.let { completePairs(it) }
            .orEmpty()

    private fun completePairs(input: PairInput): List<RankingPair> {
        val query = checkNotNull(input.query)
        val expected = checkNotNull(input.expected)
        val trace = checkNotNull(input.trace)
        val candidates = trace.fused.groupBy { it.uri }
            .mapValues { (_, hits) -> hits.minOf { it.rank } }
            .entries
            .sortedBy { it.value }
        val positive = candidates.firstOrNull { it.key.endsWith(expected) } ?: return emptyList()
        val above = candidates.filter { it.value < positive.value }
        val below = candidates.filter { it.value > positive.value }.take(MAX_EASY_NEGATIVES)
        return (above + below).map { negative ->
            RankingPair(
                groupUri = expected,
                positive = features(query, trace.legs, positive, trace.fused),
                negative = features(query, trace.legs, negative, trace.fused),
            )
        }
    }

    private fun features(
        query: String,
        legs: List<LegTrace>,
        candidate: Map.Entry<String, Int>,
        fused: List<TracedHit>,
    ): RankerFeatures {
        val hit = fused.first { it.uri == candidate.key && it.rank == candidate.value }
        return RankerFeatureExtractor.of(
            query,
            hit.uri,
            CandidateRanks(
                fused = hit.rank,
                leg = bestLegRank(legs, hit.uri),
                vector = hit.vectorRank,
                text = hit.textRank,
            ),
        )
    }

    private fun bestLegRank(legs: List<LegTrace>, uri: String): Int? =
        legs.asSequence()
            .flatMap { it.hits.asSequence() }
            .filter { it.uri == uri }
            .minOfOrNull { it.rank }
}
