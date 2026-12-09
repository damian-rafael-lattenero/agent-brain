package dev.lattenero.brain.rag

import dev.lattenero.brain.chat.ChatProvider
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@Serializable
data class AnswerRequest(val query: String, val k: Int = RagStore.DEFAULT_K)

/** What the chat model returned; citation numbers point into the numbered retrieval context. */
@Serializable
data class GroundedAnswer(val answer: String = "", val citations: List<Int> = emptyList())

/** A response either carries evidence-backed text or abstains; the two states cannot mix. */
@Serializable
sealed interface AnswerOutcome {
    val answer: String
    fun evidence(embedModel: String, chatModel: String): AnswerEvidence.Served

    @Serializable
    @SerialName("grounded")
    data class Grounded(
        override val answer: String,
        val citations: List<Citation>,
    ) : AnswerOutcome {
        override fun evidence(embedModel: String, chatModel: String): AnswerEvidence.Grounded =
            AnswerEvidence.Grounded(embedModel, chatModel, answer, citations)
    }

    @Serializable
    @SerialName("insufficient_evidence")
    data class InsufficientEvidence(
        override val answer: String = AnswerService.INSUFFICIENT_ANSWER,
    ) : AnswerOutcome {
        override fun evidence(embedModel: String, chatModel: String): AnswerEvidence.InsufficientEvidence =
            AnswerEvidence.InsufficientEvidence(embedModel, chatModel, answer)
    }
}

@Serializable
data class AnswerResponse(
    val query: String,
    val outcome: AnswerOutcome,
    val hits: List<Hit>,
    val embedModel: String,
    val chatModel: String,
)

/** The persisted answer state. Query-only log rows have no answer status. */
enum class AnswerStatus(val wire: String) {
    GROUNDED("grounded"),
    INSUFFICIENT_EVIDENCE("insufficient_evidence"),
    INVALID_MODEL_OUTPUT("invalid_model_output"),
    ;

    companion object {
        fun parse(text: String): AnswerStatus? = entries.firstOrNull { it.wire == text }
    }
}

/** One answer row's variant-specific fields, already projected without inspection. */
data class AnswerLogEvidence(
    val status: AnswerStatus,
    val text: String?,
    val citations: List<Citation>,
    val failure: String?,
)

/** Complete answer evidence, flat enough to persist and reconstruct at the usage-eval boundary. */
@Serializable
sealed interface AnswerEvidence {
    val embedModel: String
    val chatModel: String
    val status: AnswerStatus
    val reviewRequired: Boolean
    fun log(): AnswerLogEvidence

    @Serializable
    sealed interface Served : AnswerEvidence {
        val answer: String
        fun outcome(): AnswerOutcome
    }

    @Serializable
    @SerialName("grounded")
    data class Grounded(
        override val embedModel: String,
        override val chatModel: String,
        override val answer: String,
        val citations: List<Citation>,
    ) : Served {
        override val status: AnswerStatus get() = AnswerStatus.GROUNDED
        override val reviewRequired: Boolean get() = false
        override fun outcome(): AnswerOutcome = AnswerOutcome.Grounded(answer, citations)
        override fun log(): AnswerLogEvidence = AnswerLogEvidence(status, answer, citations, null)
    }

    @Serializable
    @SerialName("insufficient_evidence")
    data class InsufficientEvidence(
        override val embedModel: String,
        override val chatModel: String,
        override val answer: String,
    ) : Served {
        override val status: AnswerStatus get() = AnswerStatus.INSUFFICIENT_EVIDENCE
        override val reviewRequired: Boolean get() = true
        override fun outcome(): AnswerOutcome = AnswerOutcome.InsufficientEvidence(answer)
        override fun log(): AnswerLogEvidence = AnswerLogEvidence(status, answer, emptyList(), null)
    }

    @Serializable
    @SerialName("invalid_model_output")
    data class InvalidModelOutput(
        override val embedModel: String,
        override val chatModel: String,
        val failure: String,
    ) : AnswerEvidence {
        override val status: AnswerStatus get() = AnswerStatus.INVALID_MODEL_OUTPUT
        override val reviewRequired: Boolean get() = true
        override fun log(): AnswerLogEvidence = AnswerLogEvidence(status, null, emptyList(), failure)
    }
}

/** One completed answer attempt, including the retrieval needed to audit a model-contract failure. */
sealed interface AnswerAttempt {
    val retrieval: QueryResponse
    val evidence: AnswerEvidence
    fun <R> fold(served: (Served) -> R, failed: (Failed) -> R): R

    data class Served(
        override val retrieval: QueryResponse,
        override val evidence: AnswerEvidence.Served,
    ) : AnswerAttempt {
        fun response(): AnswerResponse = AnswerResponse(
            query = retrieval.query,
            outcome = evidence.outcome(),
            hits = retrieval.hits,
            embedModel = retrieval.embedModel,
            chatModel = evidence.chatModel,
        )

        override fun <R> fold(served: (Served) -> R, failed: (Failed) -> R): R = served(this)
    }

    data class Failed(
        override val retrieval: QueryResponse,
        override val evidence: AnswerEvidence.InvalidModelOutput,
    ) : AnswerAttempt {
        override fun <R> fold(served: (Served) -> R, failed: (Failed) -> R): R = failed(this)
    }
}

/**
 * The grounded answer lane: [RagService] owns retrieval, [ChatProvider] owns the
 * model effect, and the companion's prompt/renderer/parser are shared with the
 * grounded eval. An empty retrieval abstains without a chat call. A model
 * answer is grounded only when it does not abstain and at least one citation
 * resolves inside the retrieved context; citation indexes are deduplicated and
 * sorted before they cross the public boundary. Invalid model output is an
 * [AnswerAttempt.Failed] value so the HTTP and telemetry edges see the same evidence.
 */
class AnswerService(
    private val retrieve: suspend (QueryRequest) -> QueryResponse,
    private val chat: ChatProvider,
) {
    constructor(rag: RagService, chat: ChatProvider) : this(rag::query, chat)

    suspend fun answer(request: AnswerRequest): AnswerAttempt {
        val retrieval = retrieve(QueryRequest(request.query, k = request.k))
        // Two refusals before the chat call: nothing retrieved, or nothing
        // CLOSE enough. The second is the calibrated confidence floor
        // (RagService.CONFIDENCE_FLOOR): on 68 real queries it flags 49/51
        // out-of-domain questions and none of the 17 in-domain ones, so an
        // out-of-domain turn costs no model tokens and cannot hallucinate.
        if (!retrieval.relevant) return served(retrieval, AnswerOutcome.InsufficientEvidence())
        return answerModel(retrieval)
    }

    private suspend fun answerModel(retrieval: QueryResponse): AnswerAttempt {
        val raw = chat.completeJson(SYSTEM, renderContext(retrieval.query, retrieval.hits), SCHEMA).text
        val modelAnswer = parseGrounded(raw) ?: return AnswerAttempt.Failed(
            retrieval,
            AnswerEvidence.InvalidModelOutput(
                embedModel = retrieval.embedModel,
                chatModel = chat.model,
                failure = "the answer model did not return JSON {answer, citations:[int]}",
            ),
        )
        val citations = modelAnswer.citations.distinct().sorted().mapNotNull { number ->
            retrieval.citations.getOrNull(number - 1)
        }
        val outcome = if (isAbstention(modelAnswer.answer) || citations.isEmpty()) {
            AnswerOutcome.InsufficientEvidence()
        } else {
            AnswerOutcome.Grounded(modelAnswer.answer, citations)
        }
        return served(retrieval, outcome)
    }

    private fun served(retrieval: QueryResponse, outcome: AnswerOutcome): AnswerAttempt.Served =
        AnswerAttempt.Served(retrieval, outcome.evidence(retrieval.embedModel, chat.model))

    private fun isAbstention(answer: String): Boolean =
        answer.isBlank() || answer.trim().removeSuffix(".").equals("unknown", ignoreCase = true)

    companion object {
        const val INSUFFICIENT_ANSWER = "I don't know from the retrieved evidence."

        const val SYSTEM =
            "You answer questions about the developer's own system using ONLY the numbered context. " +
                "Return JSON only: {\"answer\": string, \"citations\": [int]}. " +
                "citations are the context numbers you actually used; never cite a number outside the context. " +
                "Answer in one short sentence. For a problem-shape question, name the abstraction and its " +
                "discriminator, not only an implementation. If the context lacks the answer, answer " +
                "\"unknown\" and cite nothing."

        val SCHEMA: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("answer") { put("type", "string") }
                putJsonObject("citations") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "integer") }
                }
            }
            put("required", buildJsonArray { listOf("answer", "citations").forEach { add(JsonPrimitive(it)) } })
        }

        private val json = Json { ignoreUnknownKeys = true }

        /** The strict model-output boundary: prose and fenced JSON are not the declared contract. */
        fun parseGrounded(raw: String): GroundedAnswer? = runCatching {
            json.decodeFromString(GroundedAnswer.serializer(), raw.trim())
        }.getOrNull()

        /** The numbered context the model cites by index; the index is the hit order, 1-based. */
        fun renderContext(question: String, hits: List<Hit>): String = buildString {
            append("QUESTION: ").append(question).append("\n\nCONTEXT:\n")
            if (hits.isEmpty()) append("(no context)\n")
            hits.forEachIndexed { index, hit ->
                append(index + 1).append(". [").append(hit.uri).append("] ")
                append(hit.content.replace("\n", " ")).append('\n')
            }
        }
    }
}
