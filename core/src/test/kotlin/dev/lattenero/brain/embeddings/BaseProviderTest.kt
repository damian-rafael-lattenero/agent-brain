package dev.lattenero.brain.embeddings

import dev.lattenero.brain.TestEnv
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode

class BaseProviderTest {
    private class Stub(override val dim: Int, private val answer: () -> List<FloatArray>) : BaseProvider() {
        override val name = "stub"
        override val model = "stub-model"
        override suspend fun embedAll(texts: List<String>): List<FloatArray> = answer()
    }

    @Test
    fun `a wrong-length vector is a DimensionMismatch that names the model`() = runTest {
        val stub = Stub(dim = 4) { listOf(FloatArray(3)) }
        assertThatThrownBy { kotlinx.coroutines.runBlocking { stub.embed(listOf("x")) } }
            .hasMessageContaining("stub/stub-model")
            .hasMessageContaining("3-dimensional")
            .hasMessageContaining("expects 4")
    }

    @Test
    fun `a wrong vector count and non-finite values are provider errors`() = runTest {
        val short = Stub(dim = 2) { listOf(FloatArray(2)) }
        assertThatThrownBy { kotlinx.coroutines.runBlocking { short.embed(listOf("a", "b")) } }
            .hasMessageContaining("1 vectors for 2 texts")
        val nan = Stub(dim = 2) { listOf(floatArrayOf(Float.NaN, 0f)) }
        assertThatThrownBy { kotlinx.coroutines.runBlocking { nan.embed(listOf("a")) } }
            .hasMessageContaining("non-finite")
    }

    @Test
    fun `health never throws, it reports the failure with detail`() = runTest {
        val broken = Stub(dim = 2) { throw ProviderUnavailable("nobody home") }
        val health = broken.health()
        assertThat(health.ok).isFalse
        assertThat(health.detail).contains("nobody home")

        val surprising = Stub(dim = 2) { throw IllegalStateException("bug") }
        assertThat(surprising.health().detail).contains("IllegalStateException").contains("bug")
    }

    @Test
    fun `batches split without losing or reordering`() {
        assertThat(BaseProvider.batches(listOf("a", "b", "c", "d", "e"), 2))
            .containsExactly(listOf("a", "b"), listOf("c", "d"), listOf("e"))
        assertThatThrownBy { BaseProvider.batches(listOf("a"), 0) }.hasMessage("batch size must be positive")
    }
}

class EmbeddingProvidersTest {
    private val client = HttpClient(MockEngine { respond("{}", HttpStatusCode.OK) })

    @Test
    fun `the factory builds the configured provider`() {
        val fake = EmbeddingProviders.create(TestEnv.config(provider = "fake"), client)
        assertThat(fake.name).isEqualTo("fake")
        assertThat(fake.model).isEqualTo("fake-hash")
        val ollama = EmbeddingProviders.create(TestEnv.config(provider = "ollama"), client)
        assertThat(ollama.name).isEqualTo("ollama")
        assertThat(ollama.model).isEqualTo("nomic-embed-text")
        val withKey = TestEnv.config(provider = "glm", extra = mapOf("GLM_API_KEY" to "k"))
        val glm = EmbeddingProviders.create(withKey, client)
        assertThat(glm.name).isEqualTo("glm")
        assertThat(glm.model).isEqualTo("embedding-3")
    }

    @Test
    fun `opencode builds with its own defaults, and the deprecated GLM_API_KEY alias still works`() {
        val config = TestEnv.config(provider = "opencode", extra = mapOf("OPENCODE_API_KEY" to "k"))
        val provider = EmbeddingProviders.create(config, client)
        assertThat(provider.name).isEqualTo("opencode")
        assertThat(provider.model).isEqualTo("qwen3-embedding-8b")
        val legacy = TestEnv.config(provider = "opencode", extra = mapOf("GLM_API_KEY" to "k"))
        assertThat(EmbeddingProviders.create(legacy, client).name).isEqualTo("opencode")
    }

    @Test
    fun `glm without a key and unknown names fail at construction`() {
        val noKey = TestEnv.config(provider = "glm").copy(glmApiKey = "")
        assertThatThrownBy { EmbeddingProviders.create(noKey, client) }
            .hasMessageContaining("GLM_API_KEY")
        assertThatThrownBy { EmbeddingProviders.create(TestEnv.config(provider = "banana"), client) }
            .hasMessage("embed_provider must be ollama, glm, opencode or fake, got 'banana'")
    }
}
