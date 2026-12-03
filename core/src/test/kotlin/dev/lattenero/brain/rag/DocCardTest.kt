package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DocCardTest {
    @Test
    fun `a card carries identity opening and headings from the whole document`() {
        val card = DocCard.from(
            "runbook.md",
            """
            # Deploy
            The migrator takes the advisory lock before applying SQL.

            # Failure
            A failed migration leaves the previous schema in place.

            # Recovery
            Inspect the ledger before retrying the deployment.
            """.trimIndent(),
        )

        assertThat(card.text)
            .startsWith("Document: runbook.md")
            .contains("The migrator takes the advisory lock before applying SQL.")
            .contains("runbook.md > Deploy")
            .contains("runbook.md > Failure")
            .contains("runbook.md > Recovery")
    }

    @Test
    fun `generated questions ride the card before the opening`() {
        val card = DocCard.from(
            "runbook.md",
            "# Deploy\nThe migrator takes the advisory lock before applying SQL.",
            questions = "- Which lock does the migrator take?\n- What happens before SQL is applied?",
        )

        assertThat(card.text)
            .contains("Questions:\n- Which lock does the migrator take?")
            .contains("Opening:\nThe migrator takes the advisory lock")
    }

    @Test
    fun `a card is deterministic bounded and ignores headings inside fences`() {
        val content = buildString {
            append("# Real\nThe opening paragraph.\n```\n# Not a section\n```\n")
            repeat(40) { index -> append("# Section $index\n${"detail ".repeat(100)}\n") }
        }

        val first = DocCard.from("large.md", content)
        val second = DocCard.from("large.md", content)

        assertThat(first).isEqualTo(second)
        assertThat(first.text.length).isLessThanOrEqualTo(DocCard.MAX_CARD_CHARS)
        assertThat(first.text).contains("large.md > Real").doesNotContain("large.md > Not a section")
    }
}
