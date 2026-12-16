package dev.lattenero.brain

import dev.lattenero.brain.io.FileIO
import dev.lattenero.brain.json.JsonValues
import dev.lattenero.brain.time.TimeValues
import kotlinx.serialization.Serializable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Instant
import java.time.OffsetDateTime

/** The shared total parsers at the JSON, time and file boundaries. */
class BoundaryParsersTest {
    @Serializable
    private data class Shape(val count: Int = 0)

    @Test
    fun `json parsers return values or null instead of throwing`() {
        assertThat(JsonValues.parseOrNull("""{"count":2}""")).isNotNull()
        assertThat(JsonValues.parseOrNull("not json")).isNull()
        assertThat(JsonValues.decode("""{"count":2}""", Shape.serializer()).getOrNull())
            .isEqualTo(Shape(2))
        assertThat(JsonValues.decode("not json", Shape.serializer()).isFailure).isTrue()
    }

    @Test
    fun `strict decode rejects unknown keys while permissive decode accepts them`() {
        val extra = """{"count":2,"other":true}"""
        assertThat(JsonValues.decode(extra, Shape.serializer(), strict = true).isFailure).isTrue()
        assertThat(JsonValues.decode(extra, Shape.serializer()).getOrNull()).isEqualTo(Shape(2))
    }

    @Test
    fun `time parsers return null on malformed text`() {
        assertThat(TimeValues.instantOrNull("2026-12-16T12:00:00Z"))
            .isEqualTo(Instant.parse("2026-12-16T12:00:00Z"))
        assertThat(TimeValues.instantOrNull("yesterday")).isNull()
        assertThat(TimeValues.offsetDateTimeOrNull("2026-12-16T12:00:00Z"))
            .isEqualTo(OffsetDateTime.parse("2026-12-16T12:00:00Z"))
        assertThat(TimeValues.offsetDateTimeOrNull("not a date")).isNull()
    }

    @Test
    fun `file read returns a failed result for a missing path`() {
        assertThat(FileIO.readString(Path.of("/no/such/agent-brain-file")).isFailure).isTrue()
    }
}
