package dev.lattenero.brain.rag

import dev.lattenero.brain.json.JsonFields
import dev.lattenero.brain.json.JsonValues
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val SINGLE_SPACE = " "

/**
 * HyDE's pure half: turn a question into a short hypothetical documentation
 * passage. The passage is embedded as a DOCUMENT (not a query), closing the
 * question-versus-answer vector gap HyDE names, while the full-text leg keeps
 * the original words.
 */
object HyDe {
    const val MAX_QUERY_CHARS = 400
    const val MAX_PASSAGE_CHARS = 1_200
    private const val MIN_PASSAGE_CHARS = 40

    private const val KEY_PASSAGE = "passage"
    private val whitespace = Regex("\\s+")

    val SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("passage", buildJsonObject { put("type", "string") })
        })
        put("required", buildJsonArray { add(JsonPrimitive("passage")) })
    }

    fun systemPrompt(): String = listOf(
        "You write a short hypothetical documentation passage that would answer a search query.",
        "Output ONLY one JSON object {\"passage\":\"...\"}.",
        "Write 1-3 English declarative sentences, at most $MAX_PASSAGE_CHARS characters,",
        "using the identifiers, file paths and terminology the answer would use.",
        "Do not answer in the first person, do not use lists or markdown,",
        "and do not mention that the passage is hypothetical.",
    ).joinToString(" ")

    fun userPrompt(query: String): String = "Query: ${query.take(MAX_QUERY_CHARS)}"

    /** The passage, or null for a blank, truncated, unparsable or out-of-bounds answer. */
    fun parse(raw: String, truncated: Boolean = false): String? {
        if (truncated) return null
        val passage = JsonValues.parseOrNull(raw.trim())
            ?.let { JsonFields.fieldContentOrNull(it, KEY_PASSAGE) }
            ?.replace(whitespace, SINGLE_SPACE)?.trim().orEmpty()
        return passage.takeIf { it.length in MIN_PASSAGE_CHARS..MAX_PASSAGE_CHARS }
    }
}
