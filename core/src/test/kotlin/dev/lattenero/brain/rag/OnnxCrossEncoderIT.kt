package dev.lattenero.brain.rag

import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The ONNX edge's two contracts: a missing artifact is a loud config error
 * (never a silent degrade), and the int8 model separates a relevant passage
 * from an irrelevant one. The artifact test skips where the model is not
 * installed (CI); the dev/holdout eval is the end-to-end receipt.
 */
class OnnxCrossEncoderIT {

    @Test
    fun `a missing artifact fails loudly`() {
        assertThatThrownBy { OnnxCrossEncoder.load(Path.of("/nonexistent/bge-reranker-base"), 512, 2) }
            .hasMessageContaining("model-int8.onnx")
    }

    @Test
    fun `the int8 artifact ranks a relevant passage above an irrelevant one`() {
        runBlocking {
            val dir = Path.of(
                System.getenv("AB_CROSS_MODEL")
                    ?: "${System.getProperty("user.home")}/.zcode/agent-brain/models/bge-reranker-base",
            )
            assumeTrue(Files.isRegularFile(dir.resolve("model-int8.onnx")), "cross-encoder model not installed")
            val encoder = OnnxCrossEncoder.load(dir, maxTokens = 512, threads = 2)
            try {
                val scores = encoder.score(
                    "What is the default timeout?",
                    listOf(
                        "The default timeout is 30 seconds; set TIMEOUT_MS to override it.",
                        "A NullPointerException at line 42 of the parser.",
                    ),
                )
                assertThat(scores).hasSize(2)
                assertThat(scores[0]).isGreaterThan(scores[1])
            } finally {
                encoder.close()
            }
        }
    }
}
