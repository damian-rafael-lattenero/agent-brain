package dev.lattenero.brain.memory

import arrow.core.Either
import dev.lattenero.brain.chat.ChatProvider
import dev.lattenero.brain.chat.ChatResult
import dev.lattenero.brain.embeddings.ProviderResilience
import dev.lattenero.brain.embeddings.withProviderResilience
import dev.lattenero.brain.json.JsonValues
import dev.lattenero.brain.rag.PhaseTracer
import dev.lattenero.brain.rag.traced
import kap.CircuitBreaker
import kap.Kap
import kap.MaxFailures
import kap.RetryAfter
import kap.SuccessThreshold
import kap.map
import kap.traced
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val log = LoggerFactory.getLogger("agent-brain.memory")

/**
 * The owner's correction (plan U8) as ONE attempt: either the model yielded
 * a rule sentence ([Either.Right], capped) or it did not ([Either.Left],
 * carrying an [ExtractionInvalid] with the reason and the raw answer for the
 * one-line evidence log). Total and pure: [parse] never throws, so a
 * rambling or degenerate judge can only move a correction between these two
 * bins, never break the worker.
 */
class CorrectionExtractor(
    private val chat: ChatProvider,
    private val timeout: Duration,
    private val tracer: PhaseTracer,
    val breaker: CircuitBreaker = CircuitBreaker(
        maxFailures = MaxFailures(ProviderResilience.DEFAULT_BREAKER_FAILURES),
        retryAfter = RetryAfter(ProviderResilience.DEFAULT_BREAKER_RESET),
        successThreshold = SuccessThreshold(ProviderResilience.DEFAULT_BREAKER_SUCCESS_THRESHOLD),
    ),
    private val attempts: Int = ProviderResilience.DEFAULT_ATTEMPTS,
    private val backoffBase: Duration = DEFAULT_BACKOFF_BASE,
) {
    val model: String get() = chat.model

    /**
     * One chat call under the SAME resilience policy as the memory extractor
     * (timeout as failure, retried with jittered backoff, circuit breaker).
     * A blank correction text is decided BEFORE the attempt: there are no
     * words to turn into a rule, so no model call is spent on it.
     */
    fun extract(text: String): Kap<Either<ExtractionInvalid, String>> {
        if (text.isBlank()) {
            return Kap { Either.Left(ExtractionInvalid(BLANK_TEXT_REASON, "")) }
        }
        return Kap { chat.completeJson(SYSTEM_PROMPT, render(text), SCHEMA) }
            .withProviderResilience(timeout, attempts, backoffBase, breaker) { attempt, error, delay ->
                log.warn(
                    "correction extraction retry {} in {}: {}",
                    attempt, delay, error.toString(),
                )
            }
            .traced(PHASE_EXTRACT, tracer)
            .map { parse(it) }
    }

    companion object {
        const val PHASE_EXTRACT = "correction-extract"
        const val BLANK_TEXT_REASON: String = "blank correction text: nothing to turn into a rule"
        val DEFAULT_BACKOFF_BASE = 500.milliseconds

        /** The owner's words bound in the prompt: corrections are short; 2 K is generous. */
        const val INPUT_CAP = 2_000

        /** The candidate sentence cap: the memory item cap, reused on purpose. */
        val MAX_CANDIDATE_CHARS: Int = MemoryExtractor.MAX_ITEM_CHARS

        const val SYSTEM_PROMPT = "You turn the owner's correction of a coding agent into ONE mechanical rule " +
            "sentence in English: the constraint the agent should have followed, as a law it can be held to. " +
            "Keep the owner's meaning; discard politeness, narrative and anything specific to the one " +
            "conversation; the rule must generalize beyond this turn. Code identifiers, file names and " +
            "numbers stay verbatim. Return JSON only: {\"rule\": \"<the one English rule sentence>\"}."

        val SCHEMA: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("rule") { put("type", "string") }
            }
            put("required", buildJsonArray { add(JsonPrimitive("rule")) })
        }

        private fun render(text: String): String = "THE OWNER'S CORRECTION:\n${text.take(INPUT_CAP)}"

        /** The first non-blank STRING inside a JSON answer: the expected "rule"
         *  key first, then any string in the object or array. */
        private fun ruleInside(element: JsonElement): String? =
            JsonValues.stringOrNull(element)?.trim()?.takeIf { it.isNotEmpty() }
                ?: JsonValues.objectOrNull(element)?.let(::ruleInsideObject)
                ?: JsonValues.arrayOrNull(element)?.firstNotNullOfOrNull(::ruleInside)

        private fun ruleInsideObject(obj: JsonObject): String? =
            obj["rule"]?.let(::ruleInside)
                ?: obj["sentence"]?.let(::ruleInside)
                ?: obj.values.firstNotNullOfOrNull(::ruleInside)

        /** The one-sentence face of a prose answer: text up to and including the first sentence terminator. */
        private fun firstSentence(text: String): String {
            val end: Int = text.indexOfFirst { it == '.' || it == '!' || it == '?' }
            return if (end >= 0) text.substring(0, end + 1).trim() else text.trim()
        }

        /**
         * The parse is TOTAL (MemoryExtractor.parseBins' law, applied to one
         * sentence): a blank answer is Invalid; a JSON answer yields the rule
         * string it carries or is Invalid as garbage; any other non-blank
         * answer is the candidate — one sentence, capped. The JSON face is
         * REAL, not defensive: the wired providers force JSON output
         * (response_format json_object / format=schema), so the schema's own
         * answer is the happy path and plain prose is the degraded one.
         */
        fun parse(result: ChatResult): Either<ExtractionInvalid, String> {
            val raw = result.text
            val trimmed = raw.trim()
            val face: Either<ExtractionInvalid, String> = when {
                trimmed.isEmpty() -> Either.Left(ExtractionInvalid("blank answer: the judge said nothing", raw))
                trimmed.startsWith("{") || trimmed.startsWith("[") -> jsonFace(raw)
                else -> Either.Right(trimmed)
            }
            return face.map { firstSentence(it).take(MAX_CANDIDATE_CHARS) }
        }

        private const val GARBAGE_NO_RULE = "JSON garbage: no rule sentence inside"
        private const val GARBAGE_NOT_JSON = "JSON garbage: not parseable JSON ("
        private const val CLOSING_PAREN = ")"

        /** The JSON face: the rule string the answer carries, or the garbage
         *  bin — with the parse failure named, never swallowed. */
        private fun jsonFace(raw: String): Either<ExtractionInvalid, String> =
            JsonValues.parse(raw).fold(
                onSuccess = { element ->
                    ruleInside(element)?.let { Either.Right(it) }
                        ?: Either.Left(ExtractionInvalid(GARBAGE_NO_RULE, raw))
                },
                onFailure = { e ->
                    Either.Left(
                        ExtractionInvalid(
                            GARBAGE_NOT_JSON + e.message?.lineSequence()?.firstOrNull() + CLOSING_PAREN,
                            raw,
                        ),
                    )
                },
            )
    }
}
