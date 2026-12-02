package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RagEmbeddingTextTest {
    @Test
    fun `nomic documents and queries get their task prefixes`() {
        assertThat(RagEmbeddingText.document("nomic-embed-text", "chunk text"))
            .isEqualTo("search_document: chunk text")
        assertThat(RagEmbeddingText.query("nomic-embed-text:latest", "the question"))
            .isEqualTo("search_query: the question")
    }

    @Test
    fun `models without the convention receive the text unchanged`() {
        assertThat(RagEmbeddingText.document("glm-embedding", "chunk text")).isEqualTo("chunk text")
        assertThat(RagEmbeddingText.query("fake-bow", "question")).isEqualTo("question")
    }

    @Test
    fun `the model test is case-insensitive`() {
        assertThat(RagEmbeddingText.usesTaskPrefixes("Nomic-Embed-Text")).isTrue()
        assertThat(RagEmbeddingText.usesTaskPrefixes("GLM")).isFalse()
    }
}
