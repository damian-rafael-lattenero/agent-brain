package dev.lattenero.brain.rag

/**
 * The embedding text RAG sends to a task-prefix model. nomic-embed-text v1.5
 * requires `search_document: ` for indexed chunks and `search_query: ` for
 * questions; without both, query and document vectors land in the wrong
 * region of the model's space and dense recall is depressed. Ollama does not
 * add the prefixes. Models without that convention (glm, fake) receive the
 * text unchanged, so this rule is total over the configured model.
 *
 * The stored chunk content and citations stay untouched: this is only the
 * text embedded, never the text served.
 */
object RagEmbeddingText {
    private const val DOCUMENT_PREFIX = "search_document: "
    private const val QUERY_PREFIX = "search_query: "

    fun document(model: String, content: String): String =
        if (usesTaskPrefixes(model)) DOCUMENT_PREFIX + content else content

    fun query(model: String, text: String): String =
        if (usesTaskPrefixes(model)) QUERY_PREFIX + text else text

    fun usesTaskPrefixes(model: String): Boolean = "nomic" in model.lowercase()
}
