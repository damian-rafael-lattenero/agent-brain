package dev.lattenero.brain.eval

import dev.lattenero.brain.rag.RetrievalTrace
import kotlinx.serialization.builtins.ListSerializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The review file is a deterministic contract: blank is pending, unknown labels never coerce. */
class EvalReviewDocumentsTest {

    @Test
    fun `exported decisions are blank and round-trip as pending`() {
        val text = EvalReviewDocuments.export(listOf(item("run-1", "case-a")))
        val parsed = EvalReviewDocuments.parse(text)

        assertThat(text).contains("\"decision\": null")
        assertThat(parsed.valid).isTrue
        assertThat(parsed.decisions).isEmpty()
        assertThat(parsed.blank).isEqualTo(1)
    }

    @Test
    fun `all three owner labels parse as decisions`() {
        val text = EvalReviewDocuments.json.encodeToString(
            ListSerializer(EvalReviewExportItem.serializer()),
            listOf(export("run-1", "a", "yes"), export("run-1", "b", "no"), export("run-1", "c", "unsure")),
        )

        val parsed = EvalReviewDocuments.parse(text)

        assertThat(parsed.valid).isTrue
        assertThat(parsed.decisions.map { it.label }).containsExactly(ReviewLabel.YES, ReviewLabel.NO, ReviewLabel.UNSURE)
        assertThat(parsed.blank).isZero
    }

    @Test
    fun `an unknown label is an error and never coerces`() {
        val text = EvalReviewDocuments.json.encodeToString(
            ListSerializer(EvalReviewExportItem.serializer()),
            listOf(export("run-1", "a", "maybe")),
        )

        val parsed = EvalReviewDocuments.parse(text)

        assertThat(parsed.valid).isFalse
        assertThat(parsed.decisions).isEmpty()
        assertThat(parsed.errors).anyMatch { it.contains("unknown decision 'maybe'") }
    }

    @Test
    fun `duplicate keys and blank identities are all reported before any write`() {
        val text = EvalReviewDocuments.json.encodeToString(
            ListSerializer(EvalReviewExportItem.serializer()),
            listOf(
                export("run-1", "a", "yes"),
                export("run-1", "a", "no"),
                export("", "b", "yes"),
                export("run-1", "", "no"),
            ),
        )

        val parsed = EvalReviewDocuments.parse(text)

        assertThat(parsed.valid).isFalse
        assertThat(parsed.errors).anyMatch { it.contains("duplicate review key run-1/a") }
        assertThat(parsed.errors).anyMatch { it.contains("blank runId") }
        assertThat(parsed.errors).anyMatch { it.contains("blank caseId") }
    }

    @Test
    fun `malformed JSON is an error value`() {
        val parsed = EvalReviewDocuments.parse("not a review file")

        assertThat(parsed.valid).isFalse
        assertThat(parsed.decisions).isEmpty()
        assertThat(parsed.errors.single()).contains("not a valid JSON array")
    }

    private fun item(runId: String, caseId: String): EvalReviewItem = EvalReviewItem(
        runId = runId,
        caseId = caseId,
        suite = "production-recall",
        kind = "recall",
        model = "model",
        caseResult = failedCase(caseId),
        createdAt = "2026-12-04T12:00:00Z",
    )

    private fun export(runId: String, caseId: String, decision: String): EvalReviewExportItem =
        EvalReviewExportItem(
            runId = runId,
            caseId = caseId,
            suite = "production-recall",
            kind = "recall",
            model = "model",
            caseResult = failedCase(caseId),
            decision = decision,
        )

    private fun failedCase(id: String): CaseResult = CaseResult(
        id = id,
        ok = false,
        durationMs = 1,
        question = "q-$id",
        expectedUri = "/doc.md",
        trace = RetrievalTrace(emptyList(), emptyList(), rerankRequested = false, reranked = false, final = emptyList()),
        failure = "miss",
    )
}
