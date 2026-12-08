package dev.lattenero.brain.embeddings

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable

/** The model behind a provider call: endpoint, name, dims, batch and the id metrics report. */
data class EmbedModelSpec(
    val baseUrl: String,
    val model: String,
    val dim: Int,
    val batchSize: Int,
    val providerName: String,
)

/**
 * OpenAI-shaped POST {base}/embeddings: the WIRE SHAPE, not the vendor.
 * Serves z.ai's GLM (`embed_provider = glm`) and OpenCode's Qwen3
 * (`embed_provider = opencode`); [EmbedModelSpec.providerName] is the id
 * metrics report.
 *
 * The key is provider-specific: OPENCODE_API_KEY for OpenCode, GLM_API_KEY
 * (or ZAI_API_KEY) for z.ai. A missing key fails at construction.
 */
class OpenAiEmbedProvider(
    private val client: HttpClient,
    private val spec: EmbedModelSpec,
    private val apiKey: String,
) : BaseProvider() {
    override val model: String get() = spec.model
    override val dim: Int get() = spec.dim
    override val name: String get() = spec.providerName
    private val endpoint = spec.baseUrl.trimEnd('/')

    init {
        if (apiKey.isBlank()) {
            throw ProviderException(
                "${spec.providerName} API key is not set (OPENCODE_API_KEY for opencode, GLM_API_KEY for z.ai); " +
                    "export it or switch embed_provider to ollama",
            )
        }
    }

    @Serializable
    private data class Request(val model: String, val input: List<String>, val dimensions: Int)

    @Serializable
    private data class Item(val index: Int = 0, val embedding: List<Float>)

    @Serializable
    private data class Response(val data: List<Item> = emptyList())

    override suspend fun embedAll(texts: List<String>): List<FloatArray> =
        batches(texts, spec.batchSize).flatMap { call(it) }

    private suspend fun call(batch: List<String>): List<FloatArray> {
        val url = "$endpoint/embeddings"
        val response = postForProvider(client, url, spec.providerName, openAiErrors { message, transient ->
            ProviderException(message, transient = transient)
        }) {
            bearerAuth(apiKey)
            setBody(Request(spec.model, batch, spec.dim))
        }
        val body: Response = response.body()
        // Items may come back out of order; `index` is authoritative.
        return body.data.sortedBy { it.index }.map { it.embedding.toFloatArray() }
    }
}
