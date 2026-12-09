package dev.lattenero.brain.rag

/**
 * The exact-name promotion: when a question names an identifier VERBATIM
 * (`SwitchKnob.spelling`, `htmlRich`, `evalMatrix`) and the served #1 does not
 * carry it while exactly ONE served document does, that document takes #1. It
 * only reorders the served list, so top-5 membership cannot regress, and the
 * two guards (the top already carrying → leave it; two carriers → ambiguous →
 * leave it) are what make it safe: on dev-120 a blanket name-match would have
 * promoted the wrong file for `evalMatrix` (the class) and `bytes_length`
 * (the command's own reference page).
 *
 * The measurement that motivates it: the rerank prompt already asks for this
 * precedence and loses it — a rule belongs in code, not in a prompt wish.
 */
internal object ExactNamePromotion {

    /**
     * The served list with the unique exact-name carrier moved to #1, or the
     * list unchanged: the top already carries a name, no hit carries one, or
     * more than one does.
     */
    fun promote(question: String, hits: List<Hit>): List<Hit> {
        val tokens = ExactQueryTerms.of(question)
        val carriers = if (hits.size <= 1 || tokens.isEmpty()) {
            emptyList()
        } else {
            hits.indices.filter { index -> ExactQueryTerms.carries(hits[index], tokens) }
        }
        // Only a single carrier, and only when it is not already #1.
        val promoted = carriers.singleOrNull()?.takeIf { it != 0 }
        return if (promoted == null) {
            hits
        } else {
            listOf(hits[promoted]) + hits.filterIndexed { index, _ -> index != promoted }
        }
    }
}
