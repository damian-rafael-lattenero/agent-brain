package dev.lattenero.brain.rag

/**
 * A bounded, document-level search representation. The deterministic baseline
 * keeps the document identity, its opening, and an outline sampled across the
 * whole document; chunk search remains responsible for the detailed evidence.
 */
data class DocCard(val text: String) {
    companion object {
        const val MAX_CARD_CHARS = 2_000
        private const val MAX_OUTLINE_CHARS = 900
        private const val MAX_OPENING_CHARS = 1_000

        fun from(title: String, content: String, chunker: Chunker = Chunker(), markdown: Boolean = true): DocCard {
            val sections = chunker.sections(title, content, markdown)
            val outline = sections.map { it.heading }.distinct().filter { it != title.trim() }
            val opening = sections.firstOrNull()?.text.orEmpty()
            val text = buildList {
                add("Document: ${title.trim()}")
                if (outline.isNotEmpty()) add("Sections:\n${outline.joinToString("\n").take(MAX_OUTLINE_CHARS)}")
                if (opening.isNotEmpty()) add("Opening:\n${opening.take(MAX_OPENING_CHARS)}")
            }.joinToString("\n\n").take(MAX_CARD_CHARS)
            return DocCard(text)
        }
    }
}
