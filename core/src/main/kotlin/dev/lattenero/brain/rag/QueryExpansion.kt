package dev.lattenero.brain.rag

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The second query leg: one short chat call restates the query in English
 * search terms, because the corpus is English and the owner asks in Spanish —
 * measured 16/11 by the `real-questions` suite: Spanish queries were captured
 * by the Spanish distractor docs (6/8) while every English query landed.
 *
 * What the restatement is depends on the language of the question ([legs],
 * the English-input law of 26/11). For an English question it is a second leg
 * and never replaces the original: both run the hybrid SEARCH and the ranked
 * lists fuse with the same RRF the SQL uses. For a question in another
 * language it IS the query — the foreign text is never searched against the
 * store. A blank or identical restatement means "no restatement", so the
 * expansion can only ADD recall — it cannot degrade a query, and a chat
 * failure degrades to the single leg (retrieval is best-effort BY DESIGN, the
 * rerank law's sibling).
 */
object QueryExpansion {

    private val json = Json { ignoreUnknownKeys = true }

    private const val MAX_QUERY_CHARS = 400

    val SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") { put("type", "string") }
        }
        put("required", buildJsonArray { add(JsonPrimitive("query")) })
    }

    fun systemPrompt(): String = "You restate a search query as 3-8 English keywords " +
        "for a documentation index. Reply with one JSON object {\"query\": \"...\"}: " +
        "the English restatement only, no explanation. Keep names and identifiers verbatim."

    fun userPrompt(query: String): String = "Query: ${query.take(MAX_QUERY_CHARS)}"

    /** One canonical vocabulary leg; [useInCoverage] is its separately measured selection opt-in. */
    private data class SynonymFamily(
        val trigger: Regex,
        val terms: String,
        val useInCoverage: Boolean = false,
    )

    /**
     * The deterministic third leg's terms: the corpus laws' CANONICAL
     * vocabulary for a paraphrase's concept words — measured 22/11, the
     * paraphrase "dispatch on data without if-else chains" lost to the
     * official docs' literal "if-else" while the law's own words (mode
     * table) win instantly. A trigger-word match yields the row's canonical
     * terms; null when nothing triggers. Pure data + a word match — no chat
     * call, and the leg can only ADD recall (the expansion law).
     */
    private val SYNONYMS: List<SynonymFamily> = listOf(
        SynonymFamily(
            Regex("\\b(dispatch|if[- ]?else|else[- ]?if|branching)\\b"),
            "mode table predicate table dispatch data priority",
        ),
        SynonymFamily(
            Regex("\\b(accumulat\\w*|collecting errors?|error accumulation)\\b"),
            "validated traverse error accumulation applicative",
        ),
        SynonymFamily(
            Regex("\\b(nullable|null checks?|optional values?)\\b"),
            "option maybe some none parse don't validate tagged records",
        ),
        SynonymFamily(
            // Both words are required: chaining effectful steps is Monad, not middleware.
            Regex("(?=.*\\bchain(?:s|ed|ing)?\\b)(?=.*\\bfeature\\b).*"),
            "add a feature to my bot chained onto another feature decorate middleware " +
                "higher order functions function composition",
            useInCoverage = true,
        ),
        SynonymFamily(
            Regex("\\bhalf[- ]?life\\b"),
            "memory_half_life_days DEFAULTS",
            useInCoverage = true,
        ),
        SynonymFamily(
            Regex("\\bfail[- ]?fast\\b"),
            "ProviderResilience DEFAULT_BREAKER_FAILURES DEFAULT_BREAKER_SUCCESS_THRESHOLD",
            useInCoverage = true,
        ),
        SynonymFamily(
            Regex("\\badvisory lock\\b"),
            "migration advisory lock runner sqldelight typed migration",
            useInCoverage = true,
        ),
        SynonymFamily(
            Regex("(?=.*\\bmigrat\\w*\\b)(?=.*\\brac(?:e|es|ing)\\b).*"),
            "migrator concurrent migrations racing advisory lock serialization",
            useInCoverage = true,
        ),
        SynonymFamily(
            Regex("\\bold memor(?:y|ies)\\b"),
            "memory lifecycle salience decay cooling archived half life",
            useInCoverage = true,
        ),
    )

    private fun matchingTerms(query: String, eligible: (SynonymFamily) -> Boolean): List<String> {
        val low = query.lowercase()
        return SYNONYMS.filter { eligible(it) && it.trigger.containsMatchIn(low) }.map { it.terms }.distinct()
    }

    /** The canonical terms for the query's concept words, or null when no trigger fires. */
    fun synonyms(query: String): String? = matchingTerms(query) { true }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(" ")

    /**
     * Coverage stays on the original wording except for a family explicitly
     * measured as safe for coverage-first selection. Candidate generation and
     * selection weights are separate decisions, not one global side effect.
     */
    fun coverageText(query: String): String =
        (listOf(query) + matchingTerms(query) { it.useInCoverage }).joinToString(" ")

    /**
     * The model's answer → the restatement, or null for "no second leg": a
     * blank answer, an unparsable one, or one identical to the input modulo
     * case and whitespace (an English query restates to itself).
     */
    fun parse(raw: String, original: String): String? {
        val restated = runCatching {
            val parsed = json.parseToJsonElement(raw.trim()) as? JsonObject
            (parsed?.get("query") as? JsonPrimitive)?.content
        }.getOrNull()?.trim().orEmpty()
        if (restated.isEmpty()) return null
        return restated.takeUnless { normalize(it) == normalize(original) }
    }

    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("\\s+"), " ").trim().trimEnd('.', '?', '!')

    /** Where one retrieval leg came from: the trace names it instead of guessing. */
    @Serializable
    enum class LegRole { ORIGINAL, RESTATEMENT, SYNONYM, SUB_QUERY, DOCUMENT, HYPOTHETICAL }

    /**
     * What the store is searched with: the text of the first leg, every leg
     * added to it, and the provenance of each leg in the same order (primary
     * first). [roles] defaults to empty for the historical two-argument shape.
     */
    data class Legs(
        val primary: String,
        val extras: List<String>,
        val roles: List<LegRole> = emptyList(),
    ) {
        fun roleAt(index: Int): LegRole = roles.getOrElse(index) {
            if (index == 0) LegRole.ORIGINAL else LegRole.SYNONYM
        }
    }

    /**
     * The legs of a query under the English-input law (26/11). An English
     * question is searched as asked and the restatement only adds a leg (the
     * expansion law of 16/11: a leg can only ADD recall). A question in another
     * language reaches the store ONLY as its English restatement — the foreign
     * text is never searched, so nothing in an English store is ever matched
     * against it. With no restatement to use (no chat wired, a failed call)
     * the question stands as asked: retrieval never breaks because a
     * translation could not run.
     */
    fun legs(text: String, restatement: String?): Legs {
        val synonym = synonyms(text)
        val foreign = English.foreignQuestion(text)
        if (!foreign || restatement == null) {
            val extras = listOfNotNull(restatement, synonym)
            val roles = buildList {
                add(LegRole.ORIGINAL)
                if (restatement != null) add(LegRole.RESTATEMENT)
                if (synonym != null) add(LegRole.SYNONYM)
            }
            return Legs(text, extras, roles)
        }
        val extras = listOfNotNull(synonym)
        return Legs(
            restatement,
            extras,
            buildList {
                add(LegRole.RESTATEMENT)
                if (synonym != null) add(LegRole.SYNONYM)
            },
        )
    }
}
