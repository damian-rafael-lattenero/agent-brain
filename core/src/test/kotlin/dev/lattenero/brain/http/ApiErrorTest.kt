package dev.lattenero.brain.http

import dev.lattenero.brain.embeddings.ProviderFailure
import dev.lattenero.brain.embeddings.ProviderUnavailable
import dev.lattenero.brain.memory.MemoryRequestException
import dev.lattenero.brain.rag.RagQueryException
import kotlinx.coroutines.CancellationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The API error ADT: one classifier at the HTTP boundary and a pure fold. */
class ApiErrorTest {
    @Test
    fun `the classifier maps request errors, provider outages and bugs`() {
        assertThat(classifyApiError(RagQueryException("bad query")))
            .isEqualTo(ApiError.BadRequest("bad query"))
        assertThat(classifyApiError(MemoryRequestException("bad memory")))
            .isEqualTo(ApiError.BadRequest("bad memory"))
        val provider = ProviderUnavailable("provider down")
        assertThat(classifyApiError(provider))
            .isEqualTo(ApiError.Unavailable(ProviderFailure.Delegate(provider)))
        val bug = IllegalStateException("bug")
        assertThat(classifyApiError(bug)).isEqualTo(ApiError.Unexpected(bug))
        val fatal = AssertionError("fatal")
        assertThat(classifyApiError(fatal)).isEqualTo(ApiError.Fatal(fatal))
    }

    @Test
    fun `cancellation propagates through the classifier`() {
        assertThatThrownBy { classifyApiError(CancellationException("stop")) }
            .hasMessage("stop")
    }

    @Test
    fun `fold dispatches to the matching case`() {
        val error = classifyApiError(ProviderUnavailable("provider down"))
        val reason: String? = error.fold(
            badRequest = { "bad" },
            unavailable = { it.reason },
            unexpected = { "unexpected" },
            fatal = { "fatal" },
        )
        assertThat(reason).isEqualTo("provider down")
    }
}
