package dev.lattenero.brain.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The chat failure ADT: one classifier at the chat edge, one outcome fold. */
class ChatFailureTest {
    private class ScriptedChat(private val failure: Throwable? = null) : ChatProvider {
        override val name = "scripted"
        override val model = "scripted-model"

        override suspend fun completeJson(system: String, user: String, schema: JsonObject): ChatResult =
            failure?.let { throw it } ?: ChatResult("{}")
    }

    @Test
    fun `chat exception classifies into the provider case and named template`() {
        val error = ChatException("overloaded")
        val failure = classifyChatFailure(error)
        assertThat(failure).isEqualTo(ChatFailure.Provider(error))
        assertThat(failure.reason).isEqualTo("overloaded")
        assertThat(failure.text(JUDGE_CALL_FAILED)).isEqualTo("judge call failed: overloaded")
    }

    @Test
    fun `an unexpected failure classifies into the base case`() {
        val error = IllegalStateException("bug")
        val failure = classifyChatFailure(error)
        assertThat(failure).isEqualTo(ChatFailure.Unexpected(error))
        assertThat(failure.reason).isEqualTo("bug")
    }

    @Test
    fun `call captures a chat exception into a failed outcome`() = runTest {
        val provider = ScriptedChat(ChatException("down"))
        val message = provider.call { completeJson("system", "user", JsonObject(emptyMap())) }.fold(
            answered = { "answered" },
            failed = { it.text(CHAT_CALL_FAILED) },
        )
        assertThat(message).isEqualTo("chat call failed: down")
    }

    @Test
    fun `call returns the answered value when the provider succeeds`() = runTest {
        val provider = ScriptedChat()
        val text = provider.call { completeJson("system", "user", JsonObject(emptyMap())) }.fold(
            answered = { it.text },
            failed = { "failed" },
        )
        assertThat(text).isEqualTo("{}")
    }

    @Test
    fun `call rethrows unexpected failures and cancellation`() {
        assertThatThrownBy {
            runBlocking {
                ScriptedChat(IllegalStateException("bug")).call {
                    completeJson("system", "user", JsonObject(emptyMap()))
                }
            }
        }.hasMessage("bug")
        assertThatThrownBy {
            runBlocking {
                ScriptedChat(CancellationException("stop")).call {
                    completeJson("system", "user", JsonObject(emptyMap()))
                }
            }
        }.hasMessage("stop")
    }
}
