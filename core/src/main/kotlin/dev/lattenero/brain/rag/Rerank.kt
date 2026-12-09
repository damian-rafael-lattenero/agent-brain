package dev.lattenero.brain.rag

import dev.lattenero.brain.json.JsonFields
import dev.lattenero.brain.json.JsonValues
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The listwise rerank: a SECOND stage over the hybrid fusion's ordering. The
 * fused RRF order comes from two legs that never read the query's words next
 * to the chunk's words; the rerank shows the chat model the query and the
 * fused top hits and asks it to order them — the recall gate's graded columns
 * (plan brujula v2 B1: MRR/recall@1/nDCG@5) are what decides whether it
 * ships. A rerank can RE-ORDER, never drop: [apply]'s output is always a
 * permutation of its input, whatever the model says.
 */
object Rerank {
    /** The rerank stage is a value: the 1-based context numbers the model wants first. */
    private val json = Json { ignoreUnknownKeys = true }

    /** One query-centered snippet rides this many characters per candidate. */
    const val SNIPPET_CHARS: SnippetChars = 2000

    /** The verdict is a permutation of at most 50 numbers; the cap bounds a confused generation. */
    const val MAX_TOKENS = 4096

    /**
     * The verdict as a value → the reordered hits. A valid index moves to its
     * verdict position; an out-of-range or repeated index is ignored; anything
     * the verdict never named keeps its fused order after the ranked prefix.
     * Pure and total: empty or null verdict = the fused order stands.
     */
    fun <T> apply(verdict: List<Int>?, hits: List<T>): List<T> {
        if (verdict.isNullOrEmpty()) return hits
        val named = mutableSetOf<Int>()
        val valid = verdict.filter { it in 1..hits.size && named.add(it) }
        val head = valid.map { hits[it - 1] }
        val rest = hits.filterIndexed { index, _ -> (index + 1) !in named }
        return head + rest
    }

    /**
     * The wide model chooses rank 1; the original five own every other slot.
     * An outside winner replaces exactly one member, never the whole selection.
     */
    fun <T> promoteWinner(ordered: List<T>, baseline: List<T>, k: Int): List<T> {
        val winner = ordered.firstOrNull() ?: return baseline.take(k)
        return (listOf(winner) + baseline.filterNot { it == winner }).take(k)
    }

    /** One candidate window and the evidence counts that rank it. */
    private data class SnippetWindow(
        val start: WindowStart,
        val lexical: CoverageCount,
        val exact: CoverageCount,
    )

    /**
     * A bounded window around the query's best lexical and exact-name matches.
     * Whole-token terms and case-insensitive identifiers are anchors; the grid
     * catches broad matches between anchors. Ties choose the earliest text.
     * No anchor keeps the historical prefix, so a query without signal never
     * moves the evidence window.
     */
    internal fun queryCenteredSnippet(
        content: String,
        terms: Terms,
        exactTerms: ExactTokens,
        maxChars: SnippetChars = SNIPPET_CHARS,
    ): String {
        require(maxChars > 0) { "snippet length must be positive, got $maxChars" }
        val text = content.replace('\n', ' ')
        return if (text.length <= maxChars) {
            text
        } else {
            val lexicalAnchors = offsets(text, terms, wholeTokens = true)
            val exactAnchors = offsets(text, exactTerms, wholeTokens = false)
            if (lexicalAnchors.isEmpty() && exactAnchors.isEmpty()) {
                text.take(maxChars)
            } else {
                val lastStart = text.length - maxChars
                val half = maxChars / 2
                val centered = (lexicalAnchors + exactAnchors).map { (it - half).coerceIn(0, lastStart) }
                val step = maxOf(1, maxChars / 4)
                val grid = generateSequence(0) { next -> (next + step).takeIf { it < lastStart } }.toList()
                val starts = (grid + listOf(lastStart) + centered).distinct().sorted()
                val best = starts.map { start ->
                    val window = text.substring(start, minOf(start + maxChars, text.length))
                    SnippetWindow(
                        start = start,
                        lexical = lexicalCoverage(window, terms),
                        exact = exactTerms.count { window.contains(it, ignoreCase = true) },
                    )
                }.maxWithOrNull(
                    compareBy<SnippetWindow> { it.lexical }.thenBy { it.exact }.thenBy { -it.start },
                )
                val start = best?.start ?: 0
                text.substring(start, minOf(start + maxChars, text.length))
            }
        }
    }

    /** Every case-insensitive offset of the tokens; lexical tokens match as whole words. */
    private fun offsets(text: String, tokens: Terms, wholeTokens: Boolean): List<WindowStart> =
        tokens.flatMap { token ->
            val escaped = Regex.escape(token)
            val pattern = if (wholeTokens) "\\b$escaped\\b" else escaped
            Regex(pattern, RegexOption.IGNORE_CASE).findAll(text).map { it.range.first }.toList()
        }

    /** The system prompt: order the numbered contexts by how well they answer the question. */
    fun systemPrompt(n: Int): String =
        "You rerank search results. You get one question and $n numbered context snippets, " +
            "each with its document title, full heading and path. " +
            "Return JSON only: {\"order\": [int]} — the context numbers, BEST first, all $n of them, " +
            "each number exactly once. Order by how well the context answers the question. " +
            "When the question names an exact command, version, file or identifier, a document whose " +
            "title, heading or path carries that exact name outranks one that only repeats generic words. " +
            "When two answer equally, keep their given order."

    /** The user turn: the question and the query-centered snippets, in the fused order. */
    fun userPrompt(query: String, hits: List<Hit>): String {
        val terms = relaxedTerms(query)
        val exactTerms = ExactQueryTerms.of(query)
        return buildString {
            append("QUESTION: ").append(query).append("\n\nCONTEXT:\n")
            hits.forEachIndexed { index, hit ->
                append(index + 1).append(". title=\"").append(hit.title)
                    .append("\" heading=\"").append(hit.heading)
                    .append("\" path=\"").append(hit.uri).append("\" :: ")
                    .append(queryCenteredSnippet(hit.content, terms, exactTerms)).append('\n')
            }
        }
    }

    val SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("order") {
                put("type", "array")
                putJsonObject("items") { put("type", "integer") }
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("order")) })
    }

    /** The model's answer → the raw 1-based numbers it named; anything else is a null verdict. */
    fun parseVerdict(raw: String): List<Int>? = runCatching {
        val order = JsonFields.fieldArrayOrNull(json.parseToJsonElement(raw.trim()), "order")
            ?: return null
        order.mapNotNull(JsonValues::intOrNull)
    }.getOrNull()
}
