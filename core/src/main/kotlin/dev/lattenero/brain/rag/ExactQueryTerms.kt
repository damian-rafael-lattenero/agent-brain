package dev.lattenero.brain.rag

/**
 * Exact tokens a question names on purpose: backticked code, version numbers,
 * SCREAMING_CASE identifiers, file paths, and the identifiers prose forgets to
 * backtick — camelCase (`evalMatrix`, `htmlRich`), dotted (`SwitchKnob.spelling`)
 * and snake (`sn_find`). A question that names one of these has an objectively
 * specific target, so a document whose title or URI carries the token should
 * outrank a document that only repeats generic words.
 */
internal object ExactQueryTerms {
    private val BACKTICKED = Regex("`([^`]+)`")
    private val VERSION = Regex("\\b\\d+\\.\\d+(?:\\.\\d+)*\\b")
    private val CONSTANT = Regex("\\b[A-Z][A-Z0-9_]{3,}\\b")
    private val FILE_PATH = Regex("\\b[\\w./-]+\\.(?:kt|kts|md|toml|sql|nu|json|ya?ml|properties)\\b")

    /**
     * The identifiers prose names without backticks. Camel/Pascal and dotted
     * names only: a plain hyphenated word (`non-trivial`, `on-prem`) is prose,
     * not a name, and promoting on it would fire on every ADR note.
     */
    private val CAMEL = Regex("""\b[a-z][A-Za-z0-9]*[A-Z][A-Za-z0-9]*\b|\b[A-Z][a-z0-9]+[A-Z][A-Za-z0-9]*\b""")
    private val DOTTED = Regex("""\b[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+\b""")
    private val SNAKE = Regex("""\b[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+\b""")

    /** Shortest identifier that can be a name rather than a dot in prose (`e.g`, `i.e`). */
    private const val MIN_IDENTIFIER = 4

    /** Lowercased, distinct tokens in stable extraction order. Ordinary prose yields none. */
    fun of(query: String): List<String> {
        val named = sequenceOf(CAMEL, DOTTED, SNAKE)
            .flatMap { pattern -> pattern.findAll(query).map { it.value } }
            .filter { it.length >= MIN_IDENTIFIER }
            .toList()
        val found = BACKTICKED.findAll(query).map { it.groupValues[1] } +
            VERSION.findAll(query).map { it.value } +
            CONSTANT.findAll(query).map { it.value } +
            FILE_PATH.findAll(query).map { it.value } +
            named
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

    /** Whether the document spells a token anywhere: identity first, then its text. */
    fun carries(hit: Hit, tokens: List<String>): Boolean =
        score(tokens, hit.title, hit.uri) > 0 || tokens.any { hit.content.contains(it, ignoreCase = true) }

    /** `job spawn` matches `job_spawn.md`; versions and paths match modulo punctuation. */
    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
}
