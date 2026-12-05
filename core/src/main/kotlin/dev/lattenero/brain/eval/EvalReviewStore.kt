package dev.lattenero.brain.eval

import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.sq.BrainDb
import dev.lattenero.brain.db.sq.Eval_reviews
import dev.lattenero.brain.rag.AnswerEvidence
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime
import java.util.UUID

/** The owner's answer to one preserved eval failure. */
@Serializable
enum class ReviewLabel(val wire: String) {
    @SerialName("yes")
    YES("yes"),
    @SerialName("no")
    NO("no"),
    @SerialName("unsure")
    UNSURE("unsure"),
    ;

    companion object {
        fun parse(text: String): ReviewLabel? = entries.firstOrNull { it.wire == text.trim().lowercase() }
    }
}

/** One failed case as preserved at eval time, with the owner's nullable decision. */
@Serializable
data class EvalReviewItem(
    val runId: String,
    val caseId: String,
    val suite: String,
    val kind: String,
    val model: String,
    val caseResult: CaseResult,
    val label: ReviewLabel? = null,
    val createdAt: String,
    val decidedAt: String? = null,
)

/** The result of applying one owner decision; never an exception for a known business outcome. */
sealed interface ReviewDecisionOutcome {
    data object Applied : ReviewDecisionOutcome
    data object AlreadyDecided : ReviewDecisionOutcome
    data object Unknown : ReviewDecisionOutcome
}

/** The eval_reviews edge: enqueue failures, read pending, apply guarded terminal decisions. */
class EvalReviewStore(private val db: Database) {
    private val json = Json

    suspend fun enqueue(report: EvalReport): Int = db.withDriver { enqueueWithin(it, report) }

    /** Runs inside the ledger's transaction; only reviewable failures become items. */
    internal fun enqueueWithin(brainDb: BrainDb, report: EvalReport): Int = report.cases
        .filter { case -> needsReview(report.kind, case) }
        .sumOf { case ->
            brainDb.evalReviewsQueries.insertReview(
                runId = UUID.fromString(report.runId),
                caseId = case.id,
                suite = report.suite,
                kind = report.kind.label,
                model = report.model,
                caseResult = json.encodeToString(CaseResult.serializer(), case),
                createdAt = OffsetDateTime.parse(report.startedAt),
            ).value.toInt()
        }

    private fun needsReview(kind: EvalKind, case: CaseResult): Boolean = when (kind) {
        EvalKind.RECALL, EvalKind.GROUNDED -> !case.ok && case.trace != null
        EvalKind.USAGE ->
            case.answerEvidence is AnswerEvidence.InsufficientEvidence ||
                case.answerEvidence is AnswerEvidence.InvalidModelOutput ||
                (!case.ok && case.verdictText != null)
        else -> false
    }

    suspend fun pending(limit: Int): List<EvalReviewItem> {
        require(limit in 1..MAX_LIMIT) { "review limit must be within 1..$MAX_LIMIT" }
        return db.withDriver {
            it.evalReviewsQueries.pendingReviews(limit.toLong()).executeAsList().map(::row)
        }
    }

    suspend fun byKey(runId: String, caseId: String): EvalReviewItem? = db.withDriver {
        it.evalReviewsQueries.reviewByKey(UUID.fromString(runId), caseId).executeAsOneOrNull()?.let(::row)
    }

    suspend fun decide(runId: String, caseId: String, label: ReviewLabel, at: OffsetDateTime): ReviewDecisionOutcome {
        val updated = db.withDriver {
            it.evalReviewsQueries.decideReview(label.wire, at, UUID.fromString(runId), caseId).value.toInt()
        }
        if (updated > 0) return ReviewDecisionOutcome.Applied
        return if (byKey(runId, caseId) == null) ReviewDecisionOutcome.Unknown else ReviewDecisionOutcome.AlreadyDecided
    }

    suspend fun pendingCount(): Long = db.withDriver {
        it.evalReviewsQueries.countPendingReviews().executeAsOne()
    }

    private fun row(it: Eval_reviews): EvalReviewItem = EvalReviewItem(
        runId = it.run_id,
        caseId = it.case_id,
        suite = it.suite,
        kind = it.kind,
        model = it.model,
        caseResult = json.decodeFromString(CaseResult.serializer(), it.case_result),
        label = it.label?.let(ReviewLabel::parse),
        createdAt = it.created_at.toInstant().toString(),
        decidedAt = it.decided_at?.toInstant()?.toString(),
    )

    companion object {
        const val MAX_LIMIT = 200
    }
}
