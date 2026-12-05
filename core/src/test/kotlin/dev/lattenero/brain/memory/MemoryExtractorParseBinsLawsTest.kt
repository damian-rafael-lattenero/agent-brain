package dev.lattenero.brain.memory

import dev.lattenero.brain.chat.ChatResult
import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Property laws over the extraction caps (plan E5): the pure
 * `(raw) -> Parsed | Invalid(reason)` bins are total, and for generated
 * answers the Parsed bin respects every cap exactly — short items dropped,
 * long ones clipped, duplicates collapsed, ten per kind, summary capped —
 * and [MemoryExtractor.parse] is its throwing twin: it either yields the
 * very same extraction or throws the very same bin as [ExtractionInvalid].
 */
class MemoryExtractorParseBinsLawsTest {

    /** Items straddling every cap: below MIN_ITEM_CHARS (8), above MAX_ITEM_CHARS (300), and in between. */
    private fun item(): Arb<String> = Arb.choice(
        Arb.int(1, 7).map { "x".repeat(it) }, // always dropped
        Arb.int(8, 20).map { "word-$it" },
        Arb.int(290, 320).map { "y".repeat(it) }, // straddles the 300 clip
    )

    /** Summaries straddling the 500 cap (summaries have no minimum: anything trimmed is kept). */
    private fun summary(): Arb<String> = Arb.choice(
        Arb.int(0, 20).map { "a summary of ${it} chars".take(it) },
        Arb.int(490, 520).map { "s".repeat(it) },
        Arb.int(1, 7).map { "z".repeat(it) },
    )

    /** A generated raw answer: the three kinds (one generated array each) plus a generated summary. */
    private fun rawAnswer(): Arb<String> = item().let { items ->
        Arb.list(items, 0..15).flatMap { facts ->
            Arb.list(items, 0..15).flatMap { decisions ->
                Arb.list(items, 0..15).flatMap { preferences ->
                    summary().map { text ->
                        buildJsonObject {
                            putJsonArray("facts") { facts.forEach { add(it) } }
                            putJsonArray("decisions") { decisions.forEach { add(it) } }
                            putJsonArray("preferences") { preferences.forEach { add(it) } }
                            put("summary", text)
                        }.toString()
                    }
                }
            }
        }
    }

    /** Generated answers the bins must reject, each with its reason. */
    private fun malformedAnswer(): Arb<String> = Arb.choice(
        Arb.string(1..30), // arbitrary text: not JSON (and if it ever parses, the bins still answer)
        Arb.int(1, 100).map { "[$it, 2]" }, // not a JSON object
        Arb.int(1, 100).map { """{"facts": $it, "decisions": [], "preferences": [], "summary": ""}""" }, // not an array
        Arb.int(1, 100).map { """{"facts": [$it], "decisions": [], "preferences": [], "summary": ""}""" }, // non-string item
        Arb.int(1, 100).map { """{"facts": [], "decisions": [], "preferences": [], "summary": {"x": $it}}""" }, // summary not a string
    )

    /** Both bins' worlds: well-formed answers and rejected ones. */
    private fun anyAnswer(): Arb<String> = Arb.choice(rawAnswer(), malformedAnswer())

    /** The spec, restated independently of the implementation. */
    private fun expectedKind(items: List<String>): List<String> = items.asSequence()
        .map { it.trim() }
        .filter { it.length >= MemoryExtractor.MIN_ITEM_CHARS }
        .map { it.take(MemoryExtractor.MAX_ITEM_CHARS) }
        .distinct()
        .take(MemoryExtractor.MAX_ITEMS_PER_KIND)
        .toList()

    private fun rawItems(parsed: JsonObject, key: String): List<String> =
        parsed[key]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()

    @Test
    fun `totality - any raw lands in exactly one bin, never an exception`() {
        runBlocking {
            checkAll(anyAnswer()) { raw ->
                val outcome = MemoryExtractor.parseBins(raw)
                val parsed = runCatching { MemoryExtractor.parse(ChatResult(raw)) }
                val expected = parsed.fold(
                    { ParseOutcome.Parsed(it) },
                    { ParseOutcome.Invalid(requireNotNull(it.message), raw) },
                )
                assertThat(outcome).isEqualTo(expected)
            }
        }
    }

    @Test
    fun `the caps hold - every kept item is in min-max, at most ten per kind, never duplicated`() {
        runBlocking {
            checkAll(rawAnswer()) { raw ->
                val extraction = MemoryExtractor.parse(ChatResult(raw))
                assertThat(MemoryExtractor.parseBins(raw)).isEqualTo(ParseOutcome.Parsed(extraction))
                for (kind in listOf(extraction.facts, extraction.decisions, extraction.preferences)) {
                    assertThat(kind.size).isLessThanOrEqualTo(MemoryExtractor.MAX_ITEMS_PER_KIND)
                    assertThat(kind).doesNotHaveDuplicates()
                    for (kept in kind) {
                        assertThat(kept.length).isGreaterThanOrEqualTo(MemoryExtractor.MIN_ITEM_CHARS)
                        assertThat(kept.length).isLessThanOrEqualTo(MemoryExtractor.MAX_ITEM_CHARS)
                        assertThat(raw).contains(kept) // every kept item came from the answer
                    }
                }
                assertThat(extraction.summary.length).isLessThanOrEqualTo(MemoryExtractor.MAX_SUMMARY_CHARS)
            }
        }
    }

    @Test
    fun `the bins equal the spec - trim, drop short, clip long, dedupe, cap per kind, in order`() {
        runBlocking {
            checkAll(rawAnswer()) { raw ->
                val extraction = MemoryExtractor.parse(ChatResult(raw))
                assertThat(MemoryExtractor.parseBins(raw)).isEqualTo(ParseOutcome.Parsed(extraction))
                val parsed = Json.parseToJsonElement(raw).jsonObject
                assertThat(extraction.facts).containsExactlyElementsOf(expectedKind(rawItems(parsed, "facts")))
                assertThat(extraction.decisions).containsExactlyElementsOf(expectedKind(rawItems(parsed, "decisions")))
                assertThat(extraction.preferences).containsExactlyElementsOf(expectedKind(rawItems(parsed, "preferences")))
            }
        }
    }

    @Test
    fun `an item over the cap survives as its exact prefix and a short one never lands`() {
        runBlocking {
            checkAll(Arb.int(301, 500)) { length ->
                val raw = """{"facts": ["${"q".repeat(length)}"], "decisions": [], "preferences": [], "summary": ""}"""
                val extraction = MemoryExtractor.parse(ChatResult(raw))
                assertThat(MemoryExtractor.parseBins(raw)).isEqualTo(ParseOutcome.Parsed(extraction))
                assertThat(extraction.facts).containsExactly("q".repeat(MemoryExtractor.MAX_ITEM_CHARS))

                val rawShort = """{"facts": ["${"x".repeat(MemoryExtractor.MIN_ITEM_CHARS - 1)}"], "decisions": [], "preferences": [], "summary": ""}"""
                val dropped = MemoryExtractor.parse(ChatResult(rawShort))
                assertThat(MemoryExtractor.parseBins(rawShort)).isEqualTo(ParseOutcome.Parsed(dropped))
                assertThat(dropped.facts).isEmpty()
            }
        }
    }

    @Test
    fun `the exact boundaries - min and max are inside, one under and one over are outside`() {
        // An item at exactly MIN is kept; at MIN-1 it is dropped (the property ranges only straddle it).
        val atMin = "m".repeat(MemoryExtractor.MIN_ITEM_CHARS)
        val underMin = "m".repeat(MemoryExtractor.MIN_ITEM_CHARS - 1)
        // An item at exactly MAX is kept unchanged; at MAX+1 it is clipped to exactly MAX (and still kept).
        val atMax = "M".repeat(MemoryExtractor.MAX_ITEM_CHARS)
        val overMax = "O".repeat(MemoryExtractor.MAX_ITEM_CHARS + 1)
        val facts = rawWith(facts = listOf(atMin, underMin, atMax, overMax))
        val extraction = MemoryExtractor.parse(ChatResult(facts))
        assertThat(MemoryExtractor.parseBins(facts)).isEqualTo(ParseOutcome.Parsed(extraction))
        assertThat(extraction.facts).containsExactly(atMin, atMax, overMax.take(MemoryExtractor.MAX_ITEM_CHARS))
        assertThat(extraction.facts.last().length).isEqualTo(MemoryExtractor.MAX_ITEM_CHARS)

        // A summary at exactly MAX is kept unchanged; at MAX+1 it is clipped to exactly MAX; blank stays empty.
        val summaryAtMax = "S".repeat(MemoryExtractor.MAX_SUMMARY_CHARS)
        val summaryOver = "T".repeat(MemoryExtractor.MAX_SUMMARY_CHARS + 1)
        val rawAtMax = rawWith(summary = summaryAtMax)
        assertThat(MemoryExtractor.parse(ChatResult(rawAtMax)).summary).isEqualTo(summaryAtMax)
        assertThat(MemoryExtractor.parseBins(rawAtMax)).isEqualTo(ParseOutcome.Parsed(MemoryExtractor.parse(ChatResult(rawAtMax))))
        val rawOver = rawWith(summary = summaryOver)
        assertThat(MemoryExtractor.parse(ChatResult(rawOver)).summary)
            .isEqualTo(summaryOver.take(MemoryExtractor.MAX_SUMMARY_CHARS))
        assertThat(MemoryExtractor.parseBins(rawOver)).isEqualTo(ParseOutcome.Parsed(MemoryExtractor.parse(ChatResult(rawOver))))
        val rawBlankSummary = rawWith(summary = "   ")
        assertThat(MemoryExtractor.parse(ChatResult(rawBlankSummary)).summary).isEmpty()
        assertThat(MemoryExtractor.parseBins(rawBlankSummary))
            .isEqualTo(ParseOutcome.Parsed(MemoryExtractor.parse(ChatResult(rawBlankSummary))))
    }

    private fun rawWith(facts: List<String> = emptyList(), summary: String = ""): String =
        buildJsonObject {
            putJsonArray("facts") { facts.forEach { add(it) } }
            putJsonArray("decisions") { }
            putJsonArray("preferences") { }
            put("summary", summary)
        }.toString()

    @Test
    fun `parse is the throwing twin of parseBins - same extraction or the same bin as the exception`() {
        runBlocking {
            checkAll(anyAnswer()) { raw ->
                val outcome = MemoryExtractor.parseBins(raw)
                val parsed = runCatching { MemoryExtractor.parse(ChatResult(raw)) }
                val expected = parsed.fold(
                    { ParseOutcome.Parsed(it) },
                    { ParseOutcome.Invalid(requireNotNull(it.message), raw) },
                )
                assertThat(outcome).isEqualTo(expected)
            }
        }
    }

    /** The 15/11 incident, verbatim: the degraded model's answers stored as salience-1.0 memories. */
    private val incidentEchoes = listOf(
        "A one-sentence summary of the turn.",
        "The user's decisions in this turn.",
        "Choices the user made in this turn.",
    )

    private fun answerWith(item: String, kind: String = "decisions"): String = buildJsonObject {
        putJsonArray("facts") { add(JsonPrimitive("The deploy completed at noon today.")) }
        if (kind == "decisions") putJsonArray("decisions") { add(JsonPrimitive(item)) } else putJsonArray("decisions") { }
        if (kind == "preferences") putJsonArray("preferences") { add(JsonPrimitive(item)) } else putJsonArray("preferences") { }
        put("summary", if (kind == "summary") item else "The turn was about a deploy.")
    }.toString()

    @Test
    fun `template echoes quarantine the whole extraction - one echo means a degenerate answer`() {
        for (echo in incidentEchoes) {
            for (kind in listOf("decisions", "preferences", "summary")) {
                val raw = answerWith(echo, kind)
                val outcome = MemoryExtractor.parseBins(raw)
                assertThat(outcome.toString()).contains("template-echo")
                assertThat(outcome).isEqualTo(
                    ParseOutcome.Invalid(
                        "template-echo: the model echoed the prompt's own fields: \"$echo\"",
                        raw,
                    ),
                )
            }
        }
    }

    @Test
    fun `an echoed fact quarantines too - the echo check covers every kind`() {
        val raw = buildJsonObject {
            putJsonArray("facts") { add(JsonPrimitive("A one-sentence summary of the turn.")) }
            putJsonArray("decisions") { }
            putJsonArray("preferences") { }
            put("summary", "")
        }.toString()
        assertThat(MemoryExtractor.parseBins(raw)).isEqualTo(
            ParseOutcome.Invalid(
                "template-echo: the model echoed the prompt's own fields: \"A one-sentence summary of the turn.\"",
                raw,
            ),
        )
    }

    @Test
    fun `case and punctuation do not hide an echo - normalization is the comparison surface`() {
        val raw = answerWith("a ONE-SENTENCE summary of the turn..!")
        assertThat(MemoryExtractor.parseBins(raw)).isEqualTo(
            ParseOutcome.Invalid(
                "template-echo: the model echoed the prompt's own fields: \"a ONE-SENTENCE summary of the turn..!\"",
                raw,
            ),
        )
    }

    @Test
    fun `real content that merely resembles the prompt stays parsed - no false positives`() {
        val raw = answerWith("The user decided to deploy the brain at noon after the gate went green.")
        val extraction = MemoryExtractor.parse(ChatResult(raw))
        assertThat(MemoryExtractor.parseBins(raw)).isEqualTo(ParseOutcome.Parsed(extraction))
        assertThat(extraction.decisions).hasSize(1)
    }
}
