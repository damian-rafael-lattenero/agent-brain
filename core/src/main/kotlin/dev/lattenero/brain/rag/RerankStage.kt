package dev.lattenero.brain.rag

/**
 * The second-stage mechanism as one closed value. [LISTWISE] is the shipped
 * chat rerank over the selected five; [CROSS] is the local cross-encoder over
 * a wider candidate window; [CROSS_THEN_LISTWISE] lets the encoder choose the
 * five and the chat model order them. The config string parses once, at
 * composition, and an unknown value fails loudly instead of degrading.
 */
enum class RerankStage(val configName: String) {
    LISTWISE("listwise"),
    CROSS("cross"),
    CROSS_THEN_LISTWISE("cross_then_listwise");

    companion object {
        fun parse(raw: String): RerankStage =
            entries.firstOrNull { it.configName == raw.trim().lowercase() }
                ?: throw IllegalArgumentException(
                    "rag_rerank_stage must be ${entries.joinToString(" | ") { it.configName }}, got '$raw'",
                )
    }
}
