package dev.lattenero.brain.rag

/**
 * Exact tokens a question names on purpose: backticked code, version numbers,
 * SCREAMING_CASE identifiers and file paths. A question that names one of
 * these has an objectively specific target, so a document whose title or URI
 * carries the token should outrank a document that only repeats generic words.
 */
internal object ExactQueryTerms {
    private val BACKTICKED = Regex("`([^`]+)`")
    private val VERSION = Regex("\\b\\d+\\.\\d+(?:\\.\\d+)*\\b")
    private val CONSTANT = Regex("\\b[A-Z][A-Z0-9_]{3,}\\b")
    private val FILE_PATH = Regex("\\b[\\w./-]+\\.(?:kt|kts|md|toml|sql|nu|json|ya?ml|properties)\\b")

    /** Lowercased, distinct tokens in stable extraction order. Ordinary prose yields none. */
    fun of(query: String): List<String> {
        val found = BACKTICKED.findAll(query).map { it.groupValues[1] } +
            VERSION.findAll(query).map { it.value } +
            CONSTANT.findAll(query).map { it.value } +
            FILE_PATH.findAll(query).map { it.value }
        return found
            .map { it.lowercase().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    /** How many exact tokens the document's title or URI carries; case-insensitive. */
    fun score(tokens: List<String>, title: String, uri: String): Int {
        if (tokens.isEmpty()) return 0
        val haystack = "$title $uri".lowercase()
        val normalizedHaystack = normalize(haystack)
        return tokens.count { token ->
            haystack.contains(token) || normalizedHaystack.contains(normalize(token))
        }
    }

    /** `job spawn` matches `job_spawn.md`; versions and paths match modulo punctuation. */
    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
}
