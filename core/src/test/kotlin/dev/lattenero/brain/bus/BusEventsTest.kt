// lang-ok: quoted record — "ñandú" is the non-ASCII round-trip fixture.
package dev.lattenero.brain.bus

import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BusEventsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `every line of the real bot publisher fixture parses`() {
        val stream = requireNotNull(ClassLoader.getSystemResourceAsStream("bus/sample-bot-publisher.jsonl")) {
            "missing bus fixture"
        }
        val lines = stream.bufferedReader().readLines().filter { it.isNotBlank() }
        assertThat(lines).hasSize(6)
        val expected = lines.map { json.decodeFromString<BusEvent>(it) }
        assertThat(lines.map { BusEvents.parse(it) })
            .containsExactlyElementsOf(expected.map(BusEvents.Parsed::Ok))
        assertThat(expected.map { it.kind }).containsExactly(
            BusKind.TURN_STARTED, BusKind.TOOL_CALL, BusKind.TOOL_RESULT,
            BusKind.TURN_COMPLETED, BusKind.USER_PROMPT, BusKind.TURN_FAILED,
        )
        assertThat(expected.map { it.instant.isAfter(java.time.Instant.EPOCH) }).allMatch { it }
        val prompt = requireNotNull(expected[0].payload["prompt"]) { "fixture prompt is missing" }
        assertThat(prompt.toString()).contains("ñandú")
    }

    @Test
    fun `the contract rejects unknown kinds, sources, empty ids and bad timestamps`() {
        assertThat(BusEvents.parse("""{"id":"a","ts":"2026-10-28T20:00:00.123Z","kind":"turn.exploded"}""").toString())
            .startsWith("Bad(reason=not a bus event:")
        assertThat(BusEvents.parse("""{"id":"a","ts":"2026-10-28T20:00:00.123Z","kind":"turn.started","source":"mystery"}""").toString())
            .startsWith("Bad(reason=not a bus event:")
        assertThat(BusEvents.parse("""{"id":"","ts":"2026-10-28T20:00:00.123Z","kind":"turn.started"}"""))
            .isEqualTo(BusEvents.Parsed.Bad("empty id"))
        assertThat(BusEvents.parse("""{"id":"a","ts":"yesterday","kind":"turn.started"}"""))
            .isEqualTo(BusEvents.Parsed.Bad("bad ts 'yesterday'"))
        assertThat(BusEvents.parse("not json at all").toString())
            .startsWith("Bad(reason=not a bus event:")
    }

    @Test
    fun `unknown fields are ignored so producers can grow the payload`() {
        val line =
            """{"id":"a","ts":"2026-10-28T20:00:00.123Z","kind":"turn.started","sid":"s",
               "turn":"1","source":"bot","payload":{},"futureField":{"x":1}}"""
        val expected = json.decodeFromString<BusEvent>(line)
        assertThat(BusEvents.parse(line)).isEqualTo(BusEvents.Parsed.Ok(expected))
        assertThat(expected.sid).isEqualTo("s")
    }

    @Test
    fun `a correction event decodes with its payload kind and text`() {
        val line =
            """{"id":"c1","ts":"2026-11-27T12:00:00.000Z","kind":"correction","sid":"bot-task-9",
               "turn":"42","source":"bot","payload":{"kind":"steer","text":"no, in English"}}"""
        val expected = json.decodeFromString<BusEvent>(line)
        assertThat(BusEvents.parse(line)).isEqualTo(BusEvents.Parsed.Ok(expected))
        assertThat(expected.kind).isEqualTo(BusKind.CORRECTION)
        assertThat(expected.sid).isEqualTo("bot-task-9")
        assertThat(expected.turn).isEqualTo("42")
        val correction = CorrectionEvent.of(expected)
        assertThat(correction.kind).isEqualTo(CorrectionKind.STEER)
        assertThat(correction.text).isEqualTo("no, in English")
    }

    @Test
    fun `the correction payload is typo-tolerant - unknown kinds degrade to explicit`() {
        listOf(null, "", "  ", "steered", "CANCEL-ALL").forEach { payloadKind ->
            val payload = if (payloadKind == null) "{}" else """{"kind":"$payloadKind","text":"always commit first"}"""
            val line = """{"id":"c2","ts":"2026-11-27T12:00:00.000Z","kind":"correction","payload":$payload}"""
            val expected = json.decodeFromString<BusEvent>(line)
            assertThat(BusEvents.parse(line)).isEqualTo(BusEvents.Parsed.Ok(expected))
            assertThat(CorrectionEvent.of(expected).kind)
                .withFailMessage("payload kind '$payloadKind' must degrade to explicit")
                .isEqualTo(CorrectionKind.EXPLICIT)
        }
    }

    @Test
    fun `the correction text defaults to empty when the payload omits it`() {
        val line = """{"id":"c3","ts":"2026-11-27T12:00:00.000Z","kind":"correction","payload":{"kind":"stop"}}"""
        val expected = json.decodeFromString<BusEvent>(line)
        assertThat(BusEvents.parse(line)).isEqualTo(BusEvents.Parsed.Ok(expected))
        assertThat(CorrectionEvent.of(expected).text).isEmpty()
    }
}
