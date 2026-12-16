package dev.lattenero.brain.time

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** Total date/time parsers at the untrusted text boundary. */
object TimeValues {
    /** ISO-8601 instant, or null when the text is not one. */
    fun instantOrNull(text: String): Instant? = try {
        Instant.parse(text)
    } catch (_: DateTimeParseException) {
        null
    }

    /** ISO-8601 offset date-time, or null when the text is not one. */
    fun offsetDateTimeOrNull(text: String): OffsetDateTime? = try {
        OffsetDateTime.parse(text)
    } catch (_: DateTimeParseException) {
        null
    }
}
