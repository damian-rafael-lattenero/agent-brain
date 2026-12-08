package dev.lattenero.brain.chat

import dev.lattenero.brain.embeddings.openAiErrors
import dev.lattenero.brain.embeddings.ollamaErrors
import dev.lattenero.brain.embeddings.postForProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.setBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** POST {base}/api/chat with `format` = the JSON schema (Ollama structured outputs), temperature 0, no streaming. */
class OllamaChatProvider(
    private val client: HttpClient,
    baseUrl: String,
    override val model: String,
    private val numPredict: Int = DEFAULT_NUM_PREDICT,
    private val numCtx: Int = DEFAULT_NUM_CTX,
) : ChatProvider {
    override val name = "ollama"
    private val baseUrl = baseUrl.trimEnd('/')

    /** Generation bounds (the 15/11 starvation incident): without `num_predict` a
     *  degenerate repetition generates to the context limit, hogging the shared
     *  runner for minutes while clients time out; without `num_ctx` the KV cache
     *  rides the model default.
     *
     *  512 was chosen believing it "covers every extraction" — the 16/11 audit
     *  disproved it: quarantined raws of 1.7-3.0 KB (~600-900 tokens) ended
     *  MID-WORD, i.e. the generator was cut at the cap and the JSON never
     *  closed. 1536 covered most replays, but two giant turns still cut at
     *  1536 (measured 16/11, honestly labelled truncated). The schema's own
     *  caps allow 3 kinds x 10 items x 300 chars + a 500-char summary =
     *  ~9.5 KB = ~2.4 K tokens, so the cap must cover the SCHEMA's ceiling,
     *  not an observed sample: num_predict 2560 with num_ctx 8192 (room for a
     *  capped 6 K-char transcript prompt plus a full-schema output; the KV
     *  cache at 8192 on a 1.5 B model is ~1 GB of unified memory). A cut from
     *  here on is visible as `done_reason: length` and the extractor
     *  quarantines it as truncated, not as bad JSON. */

    @Serializable
    private data class Message(val role: String, val content: String)

    @Serializable
    private data class Response(
        val message: Message? = null,
        val prompt_eval_count: Int? = null,
        val eval_count: Int? = null,
        /** `stop` = the model finished; `length` = the num_predict cap cut it. */
        @SerialName("done_reason") val doneReason: String? = null,
        val error: String? = null,
    )

    override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult =
        completeJson(system, user, schema, maxTokens = null)

    override suspend fun completeJson(
        system: String,
        user: String,
        schema: JsonObject,
        maxTokens: Int?,
    ): ChatResult {
        val url = "$baseUrl/api/chat"
        val body: JsonElement = buildJsonObject {
            put("model", model)
            put("stream", false)
            put("format", schema)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", system) })
                add(buildJsonObject { put("role", "user"); put("content", user) })
            }
            put("options", buildJsonObject {
                put("temperature", 0)
                put("num_predict", maxTokens ?: numPredict)
                put("num_ctx", numCtx)
            })
        }
        val response = postForProvider(client, url, "ollama chat", ollamaErrors(model) { message, transient ->
            ChatException(message, transient = transient)
        }) {
            setBody(body)
        }
        val parsed: Response = response.body()
        val content = parsed.message?.content ?: throw ChatException("ollama chat answered without a message: ${parsed.error ?: "?"}")
        return ChatResult(
            content,
            parsed.prompt_eval_count,
            parsed.eval_count,
            truncated = parsed.doneReason == "length",
        )
    }

    companion object {
        const val DEFAULT_NUM_PREDICT = 2_560
        const val DEFAULT_NUM_CTX = 8_192
    }
}

/** POST {base}/chat/completions with response_format json_object (OpenAI-shaped), temperature 0. */
class OpenAiChatProvider(
    private val client: HttpClient,
    baseUrl: String,
    override val model: String,
    private val apiKey: String,
    /** Optional extra headers some gateways demand — OpenCode Zen requires `x-opencode-session`. */
    private val extraHeaders: Map<String, String> = emptyMap(),
) : ChatProvider {
    // The WIRE SHAPE, not the vendor: this class serves any OpenAI-compatible
    // endpoint (z.ai GLM, OpenCode Zen's deepseek, ...) — the name must not
    // claim one vendor.
    override val name = "openai"
    private val baseUrl = baseUrl.trimEnd('/')

    init {
        if (apiKey.isBlank()) {
            throw ChatException(
                "OPENAI_API_KEY (or OPENCODE_API_KEY) is not set; export it or switch chat_provider to ollama",
            )
        }
    }

    @Serializable
    private data class Message(val role: String, val content: String)

    @Serializable
    private data class Choice(
        val message: Message,
        /** `stop` = the model finished; `length` = the output cap cut it. */
        @SerialName("finish_reason") val finishReason: String? = null,
    )

    @Serializable
    private data class Usage(
        @SerialName("prompt_tokens") val promptTokens: Int? = null,
        @SerialName("completion_tokens") val completionTokens: Int? = null,
    )

    @Serializable
    private data class Response(val choices: List<Choice> = emptyList(), val usage: Usage? = null)

    override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult =
        completeJson(system, user, schema, maxTokens = null)

    override suspend fun completeJson(
        system: String,
        user: String,
        schema: JsonObject,
        maxTokens: Int?,
    ): ChatResult {
        val url = "$baseUrl/chat/completions"
        val body: JsonElement = buildJsonObject {
            put("model", model)
            put("temperature", 0)
            maxTokens?.let {
                put("max_tokens", it)
                // A capped generation is the bounded-output lane: CoT tokens
                // would consume the budget and leave `content` empty.
                put("thinking", buildJsonObject { put("type", "disabled") })
            }
            put("response_format", buildJsonObject { put("type", "json_object") })
            putJsonArray("messages") {
                val systemPrompt = system + "\nThe JSON must match this schema: " + schema
                add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                add(buildJsonObject { put("role", "user"); put("content", user) })
            }
        }
        val response = postForProvider(
            client,
            url,
            "openai chat",
            openAiErrors { message, transient -> ChatException(message, transient = transient) },
        ) {
            headers.append("Authorization", "Bearer $apiKey")
            extraHeaders.forEach { (name, value) -> headers.append(name, value) }
            setBody(body)
        }
        val parsed: Response = response.body()
        val choice = parsed.choices.firstOrNull()
            ?: throw ChatException("the OpenAI-compatible provider answered without choices")
        return ChatResult(
            choice.message.content,
            parsed.usage?.promptTokens,
            parsed.usage?.completionTokens,
            truncated = choice.finishReason == "length",
        )
    }
}

/**
 * Scripted answers for tests; records every call. The responder stays LAST so
 * the trailing-lambda call sites (`FakeChatProvider { _, _ -> ... }`) keep working.
 */
class FakeChatProvider(
    /** Script the provider's truncation signal (done_reason: length) when a test needs it. */
    private val truncated: Boolean = false,
    private val responder: (system: String, user: String) -> String = { _, _ -> "{}" },
) : ChatProvider {
    override val name = "fake"
    override val model = "fake-chat"
    val calls = ArrayList<Pair<String, String>>()

    override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult {
        calls += system to user
        return ChatResult(
            responder(system, user),
            promptTokens = user.length / 4,
            completionTokens = 20,
            truncated = truncated,
        )
    }

    companion object {
        fun json(vararg pairs: Pair<String, JsonElement>): String = JsonObject(pairs.toMap()).toString()
        fun strings(vararg items: String): JsonElement = kotlinx.serialization.json.JsonArray(items.map { JsonPrimitive(it) })
    }
}
