package dev.lattenero.brain.bus

import dev.lattenero.brain.json.JsonValues
import dev.lattenero.brain.time.TimeValues
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.Locale

private const val NOT_EVENT_LINE = "not a bus event: %s"
private const val EMPTY_ID = "empty id"
private const val BAD_TS_LINE = "bad ts '%s'"

/** The event taxonomy on the wire (bot ADR-019); the wire string rides [SerialName] and [wire]. */
@Serializable
enum class BusKind(val wire: String) {
    @SerialName("user.prompt") USER_PROMPT("user.prompt"),
    @SerialName("turn.started") TURN_STARTED("turn.started"),
    @SerialName("tool.call") TOOL_CALL("tool.call"),
    @SerialName("tool.result") TOOL_RESULT("tool.result"),
    @SerialName("turn.completed") TURN_COMPLETED("turn.completed"),
    @SerialName("turn.failed") TURN_FAILED("turn.failed"),

    /** The owner's 👍/👎 on a sealed turn (audit: the first preference data). */
    @SerialName("turn.feedback") TURN_FEEDBACK("turn.feedback"),

    /**
     * The owner's correction of the agent's course (plan U8): the words carry
     * a rule the agent should have followed. The payload carries the correction
     * kind (steer | stop | cancel | explicit) and the owner's text.
     */
    @SerialName("correction") CORRECTION("correction"),
}

/** Who produced the event. */
@Serializable
enum class BusSource(val wire: String) {
    @SerialName("bot") BOT("bot"),
    @SerialName("hook") HOOK("hook"),
}

/**
 * The bus contract (bot ADR-019): one JSON object per line. Unknown fields
 * are ignored so producers can grow the payload without a lockstep release;
 * the seven top-level fields are the contract, and the taxonomy is a TYPE:
 * an unknown kind or source fails the decode (the parse edge below turns it
 * into a value, never a thrown), so no downstream code can ever see an
 * off-taxonomy event.
 */
@Serializable
data class BusEvent(
    val id: String,
    val ts: String,
    val kind: BusKind,
    val sid: String = "",
    val turn: String = "",
    val source: BusSource = BusSource.BOT,
    val payload: JsonObject = JsonObject(emptyMap()),
) {
    val instant: Instant get() = Instant.parse(ts)
}

object BusEvents {
    sealed interface Parsed {
        fun <R> fold(ok: (BusEvent) -> R, bad: (String) -> R): R

        data class Ok(val event: BusEvent) : Parsed {
            override fun <R> fold(ok: (BusEvent) -> R, bad: (String) -> R): R = ok(event)
        }

        data class Bad(val reason: String) : Parsed {
            override fun <R> fold(ok: (BusEvent) -> R, bad: (String) -> R): R = bad(reason)
        }
    }

    /** A malformed line is reported, never thrown: the bus is append-only and one bad line must not stop the tail. */
    fun parse(line: String): Parsed =
        JsonValues.decode(line, BusEvent.serializer()).fold(
            onSuccess = { event ->
                when {
                    event.id.isBlank() -> Parsed.Bad(EMPTY_ID)
                    TimeValues.instantOrNull(event.ts) == null ->
                        Parsed.Bad(BAD_TS_LINE.format(Locale.ROOT, event.ts))
                    else -> Parsed.Ok(event)
                }
            },
            onFailure = { e ->
                Parsed.Bad(NOT_EVENT_LINE.format(Locale.ROOT, e.message?.lineSequence()?.firstOrNull()))
            },
        )
}
