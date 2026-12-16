package dev.lattenero.brain.eval

import dev.lattenero.brain.json.JsonValues
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One exported pending item: complete evidence plus the owner's editable decision. */
@Serializable
data class EvalReviewExportItem(
    val runId: String,
    val caseId: String,
    val suite: String,
    val kind: String,
    val model: String,
    val caseResult: CaseResult,
    val decision: String? = null,
)

/** One validated owner decision, keyed to the eval run and case. */
data class ReviewDecision(val runId: String, val caseId: String, val label: ReviewLabel)

/** Parse outcome as a value: valid decisions, blank skips, and every error found before any write. */
data class ReviewImportParse(
    val decisions: List<ReviewDecision>,
    val blank: Int,
    val errors: List<String>,
) {
    val valid: Boolean get() = errors.isEmpty()
}

/** The deterministic JSON file contract for human adjudication. */
object EvalReviewDocuments {
    internal val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun export(items: List<EvalReviewItem>): String = json.encodeToString(
        ListSerializer(EvalReviewExportItem.serializer()),
        items.map {
            EvalReviewExportItem(
                runId = it.runId,
                caseId = it.caseId,
                suite = it.suite,
                kind = it.kind,
                model = it.model,
                caseResult = it.caseResult,
            )
        },
    )

    fun parse(text: String): ReviewImportParse {
        val items = decode(text).getOrElse { error ->
            return ReviewImportParse(
                emptyList(),
                0,
                listOf("review file is not a valid JSON array: ${error.message}"),
            )
        }
        val decisions = items.mapNotNull(::decisionOf)
        val duplicates = items
            .groupBy { it.runId to it.caseId }
            .filterValues { it.size > 1 }
            .keys
            .map { (runId, caseId) -> "duplicate review key $runId/$caseId" }
        return ReviewImportParse(
            decisions = decisions,
            blank = items.count { it.decision?.trim().isNullOrEmpty() },
            errors = items.flatMap(::errorsOf) + duplicates,
        )
    }

    private fun decode(text: String): Result<List<EvalReviewExportItem>> =
        JsonValues.decode(text, ListSerializer(EvalReviewExportItem.serializer()))

    private fun decisionOf(item: EvalReviewExportItem): ReviewDecision? {
        val label = item.decision?.trim()?.takeIf { it.isNotEmpty() }?.let(ReviewLabel::parse)
        return label?.let { ReviewDecision(item.runId, item.caseId, it) }
    }

    private fun errorsOf(item: EvalReviewExportItem): List<String> {
        val identity = listOfNotNull(
            if (item.runId.isBlank()) "a review row has a blank runId" else null,
            if (item.caseId.isBlank()) "a review row has a blank caseId" else null,
        )
        val decisionText = item.decision?.trim().orEmpty()
        if (decisionText.isEmpty() || ReviewLabel.parse(decisionText) != null) return identity
        return identity + "unknown decision '$decisionText' for ${item.runId}/${item.caseId}"
    }
}
