package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Exact query tokens must be extracted only when the question names one. */
class ExactQueryTermsTest {

    @Test
    fun `backticks versions constants and paths are exact tokens`() {
        val query = "What does `job spawn` return for SPECTATOR_SCAN in gradle/libs.versions.toml at 2.3.20?"
        assertThat(ExactQueryTerms.of(query)).contains(
            "job spawn",
            "spectator_scan",
            "gradle/libs.versions.toml",
            "2.3.20",
        )
    }

    @Test
    fun `ordinary prose yields no exact tokens`() {
        assertThat(ExactQueryTerms.of("what happens when a new fact contradicts an older one?"))
            .isEmpty()
        assertThat(ExactQueryTerms.of("is this a non-trivial on-prem setup?"))
            .isEmpty()
    }

    /**
     * Names prose forgets to backtick are exact too (dev-120: `evalMatrix`,
     * `htmlRich` and `SwitchKnob.spelling` were named bare, and the served #1
     * was prose). Camel/Pascal, dotted and snake only: hyphenated prose is not
     * a name.
     */
    @Test
    fun `bare camel dotted and snake identifiers are exact tokens`() {
        val query = "What does evalMatrix write, what does htmlRich do, and what does SwitchKnob.spelling accept in sn_find?"
        assertThat(ExactQueryTerms.of(query)).contains(
            "evalmatrix",
            "htmlrich",
            "switchknob.spelling",
            "switchknob",
            "sn_find",
        )
    }

    @Test
    fun `score matches title or uri case-insensitively`() {
        val tokens = listOf("2.3.20", "job spawn")
        assertThat(ExactQueryTerms.score(tokens, "What's new in Kotlin 2.3.20", "whatsnew2320.md"))
            .isEqualTo(1)
        assertThat(ExactQueryTerms.score(tokens, "Background Jobs", "commands/docs/job_spawn.md"))
            .isEqualTo(1)
        assertThat(ExactQueryTerms.score(tokens, "Unrelated", "other.md")).isZero()
    }

    @Test
    fun `exact title outranks higher prose coverage`() {
        val exact = candidate(10, "What's new in Kotlin 2.3.20", "u10", "no query words here")
        val prose = candidate(20, "Release history", "u20", "kotlin release date version history")
        val selected = DocumentSelection.select(
            listOf(exact, prose),
            k = 1,
            terms = listOf("kotlin", "release", "date", "version"),
            coverage = mapOf(DocId(20) to 4),
            exactTerms = listOf("2.3.20"),
        )
        assertThat(selected.single().docId.value).isEqualTo(10L)
    }

    @Test
    fun `a tied exact token does not override coverage`() {
        val first = candidate(10, "Kotlin 2.3.20 notes", "u10", "generic page")
        val second = candidate(20, "Kotlin 2.3.20 release", "u20", "kotlin release date 2.3.20")
        val selected = DocumentSelection.select(
            listOf(first, second),
            k = 1,
            terms = listOf("kotlin", "release", "date"),
            coverage = mapOf(DocId(20) to 3),
            exactTerms = listOf("2.3.20"),
        )
        assertThat(selected.single().docId.value).isEqualTo(20L)
    }

    private fun candidate(doc: Long, title: String, uri: String, content: String): DocumentCandidate {
        val chunk = ScoredChunk(
            Hit(ChunkId(doc), DocId(doc), uri, title, "h", 0, content, 0.0, null, null),
            0.0,
        )
        return DocumentCandidate(DocId(doc), uri, 0.0, 0.0, listOf(chunk), title)
    }
}
