package dev.lattenero.brain.embeddings

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable

/**
 * OpenAI-shaped POST {base}/embeddings: the WIRE SHAPE, not the vendor.
 * Serves z.ai's GLM (`embed_provider = glm`) and OpenCode's Qwen3
 * (`embed_provider = opencode`); [providerName] is the id metrics report.
 *
 * The key is provider-specific: OPENCODE_API_KEY for OpenCode, GLM_API_KEY
 * (or ZAI_API_KEY) for z.ai. A missing key fails at construction.
 */
class OpenAiEmbedProvider(
    private val client: HttpClient,
    baseUrl: String,
    override val model: String,
    override val dim: Int,
    private val batchSize: Int,
    private val apiKey: String,
    private val providerName: String,
) : BaseProvider() {
    override val name = providerName
    private val baseUrl = baseUrl.trimEnd('/')

    init {
        if (apiKey.isBlank()) {
            throw ProviderException(
                "$providerName API key is not set (OPENCODE_API_KEY for opencode, GLM_API_KEY for z.ai); " +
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
        batches(texts, batchSize).flatMap { call(it) }

    private suspend fun call(batch: List<String>): List<FloatArray> {
        val url = "$baseUrl/embeddings"
        val response = postForProvider(client, url, providerName, openAiErrors(::ProviderException)) {
            bearerAuth(apiKey)
            setBody(Request(model, batch, dim))
        }
        val body: Response = response.body()
        // Items may come back out of order; `index` is authoritative.
        return body.data.sortedBy { it.index }.map { it.embedding.toFloatArray() }
    }
}
