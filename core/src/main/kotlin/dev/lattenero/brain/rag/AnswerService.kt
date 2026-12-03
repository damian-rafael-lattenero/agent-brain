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

    @Serializable
    @SerialName("grounded")
    data class Grounded(
        override val answer: String,
        val citations: List<Citation>,
    ) : AnswerOutcome

    @Serializable
    @SerialName("insufficient_evidence")
    data class InsufficientEvidence(
        override val answer: String = AnswerService.INSUFFICIENT_ANSWER,
    ) : AnswerOutcome
}

@Serializable
data class AnswerResponse(
    val query: String,
    val outcome: AnswerOutcome,
    val hits: List<Hit>,
    val embedModel: String,
    val chatModel: String,
)

/** The model's response crossed the provider boundary but did not honor the answer contract. */
class AnswerException(message: String) : IllegalStateException(message)

/**
 * The grounded answer lane: [RagService] owns retrieval, [ChatProvider] owns the
 * model effect, and the companion's prompt/renderer/parser are shared with the
 * grounded eval. An empty retrieval abstains without a chat call. A model
 * answer is grounded only when it does not abstain and at least one citation
 * one citation resolves inside the retrieved context; citation indexes are
 * deduplicated and sorted before they cross the public boundary.
 */
class AnswerService(
    private val retrieve: suspend (QueryRequest) -> QueryResponse,
    private val chat: ChatProvider,
) {
    constructor(rag: RagService, chat: ChatProvider) : this(rag::query, chat)

    suspend fun answer(request: AnswerRequest): AnswerResponse {
        val retrieval = retrieve(QueryRequest(request.query, k = request.k))
        if (retrieval.hits.isEmpty()) {
            return response(retrieval, AnswerOutcome.InsufficientEvidence())
        }
        val raw = chat.completeJson(SYSTEM, renderContext(retrieval.query, retrieval.hits), SCHEMA).text
        val modelAnswer = parseGrounded(raw)
            ?: throw AnswerException("the answer model did not return JSON {answer, citations:[int]}")
        val citations = modelAnswer.citations.distinct().sorted().mapNotNull { number ->
            retrieval.citations.getOrNull(number - 1)
        }
        val outcome = if (isAbstention(modelAnswer.answer) || citations.isEmpty()) {
            AnswerOutcome.InsufficientEvidence()
        } else {
            AnswerOutcome.Grounded(modelAnswer.answer, citations)
        }
        return response(retrieval, outcome)
    }

    private fun response(retrieval: QueryResponse, outcome: AnswerOutcome): AnswerResponse = AnswerResponse(
        query = retrieval.query,
        outcome = outcome,
        hits = retrieval.hits,
        embedModel = retrieval.embedModel,
        chatModel = chat.model,
    )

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
