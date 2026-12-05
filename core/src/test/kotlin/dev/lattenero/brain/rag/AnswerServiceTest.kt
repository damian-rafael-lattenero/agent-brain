package dev.lattenero.brain.rag

import dev.lattenero.brain.chat.FakeChatProvider
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AnswerServiceTest {
    private val maybePrompt =
        "I want to wrap a value that it is present almost alwats but some times it is absent"
    private val parallelPrompt = "I want three parallel processes running and subscribe"
    private val chainingPrompt =
        "I want to add this extra feature to my bot mirror kotlin and it is chain to the other feature"

    private fun hit(uri: String, content: String): Hit = Hit(
        chunkId = ChunkId(1),
        docId = DocId(1),
        uri = uri,
        title = uri.substringAfterLast('/'),
        heading = "problem shapes",
        ordinal = 0,
        content = content,
        score = 0.03,
        vectorRank = 1,
        textRank = null,
        similarity = 0.7,
    )

    private fun retrieval(
        hits: List<Hit> = listOf(hit("/problem-shapes.md", "Maybe / Option: absence is a value.")),
        relevant: Boolean = true,
    ): QueryResponse = QueryResponse(
        query = "the question",
        embedModel = "fake-embed",
        hits = hits,
        citations = hits.map { Citation(it.uri, it.title, it.heading, it.ordinal, it.score) },
        relevant = relevant,
    )

    @Test
    fun `the owner's literal problem-shape prompts reach the model verbatim`(): Unit = runBlocking {
        val questions = listOf(maybePrompt, parallelPrompt, chainingPrompt)
        val chat = FakeChatProvider { _, _ -> """{"answer":"unknown","citations":[]}""" }
        val service = AnswerService(
            retrieve = { request -> retrieval().copy(query = request.query) },
            chat = chat,
        )

        questions.forEach { question -> service.answer(AnswerRequest(question)) }

        assertThat(chat.calls.map { it.second.lineSequence().first() })
            .containsExactlyElementsOf(questions.map { "QUESTION: $it" })
        assertThat(chat.calls).hasSize(3)
    }

    @Test
    fun `a named abstraction with a valid citation is grounded`(): Unit = runBlocking {
        val evidence = retrieval()
        val chat = FakeChatProvider { _, _ ->
            """{"answer":"Use Maybe / Option: absence is a value.","citations":[9,1,1]}"""
        }
        val response = served(AnswerService(retrieve = { evidence }, chat = chat).answer(AnswerRequest(maybePrompt)))

        val grounded = response.outcome as AnswerOutcome.Grounded
        assertThat(grounded.answer).contains("Maybe / Option")
        assertThat(grounded.citations).containsExactlyElementsOf(evidence.citations)
        assertThat(response.chatModel).isEqualTo("fake-chat")
    }

    @Test
    fun `an abstention never carries citations`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> """{"answer":"unknown","citations":[1]}""" }
        val attempt = AnswerService(retrieve = { retrieval() }, chat = chat).answer(AnswerRequest(maybePrompt))

        assertThat(attempt.evidence).isInstanceOf(AnswerEvidence.InsufficientEvidence::class.java)
        assertThat(served(attempt).outcome).isEqualTo(AnswerOutcome.InsufficientEvidence())
    }

    @Test
    fun `an answer without a valid citation is insufficient evidence`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> """{"answer":"Maybe","citations":[9]}""" }
        val attempt = AnswerService(retrieve = { retrieval() }, chat = chat).answer(AnswerRequest(maybePrompt))

        assertThat(attempt.evidence).isInstanceOf(AnswerEvidence.InsufficientEvidence::class.java)
        assertThat(served(attempt).outcome).isEqualTo(AnswerOutcome.InsufficientEvidence())
    }

    @Test
    fun `empty retrieval abstains without a model call`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> error("the model must not be called") }
        val service = AnswerService(retrieve = { retrieval(hits = emptyList()) }, chat = chat)

        val attempt = service.answer(AnswerRequest("an unrelated question"))

        assertThat(attempt.evidence).isInstanceOf(AnswerEvidence.InsufficientEvidence::class.java)
        assertThat(served(attempt).outcome).isEqualTo(AnswerOutcome.InsufficientEvidence())
        assertThat(chat.calls).isEmpty()
    }

    @Test
    fun `malformed model output is an edge failure with its retrieval evidence`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> "Maybe, without the JSON contract" }
        val service = AnswerService(retrieve = { retrieval() }, chat = chat)

        val attempt = service.answer(AnswerRequest(maybePrompt))

        val failed = attempt as AnswerAttempt.Failed
        assertThat(failed.evidence.failure).contains("did not return JSON")
        assertThat(failed.retrieval.hits).isNotEmpty()
    }

    @Test
    fun `every grounded citation is a distinct member of the retrieved context`(): Unit = runBlocking {
        checkAll(100, Arb.list(Arb.int(-2..8), 0..10)) { numbers ->
            val evidence = retrieval()
            val encoded = numbers.joinToString(",")
            val chat = FakeChatProvider { _, _ -> """{"answer":"Maybe","citations":[$encoded]}""" }
            val response = served(AnswerService(retrieve = { evidence }, chat = chat).answer(AnswerRequest(maybePrompt)))
            val validNumbers = numbers.filter { it in 1..evidence.hits.size }

            if (validNumbers.isEmpty()) {
                assertThat(response.outcome).isEqualTo(AnswerOutcome.InsufficientEvidence())
            } else {
                val grounded = response.outcome as AnswerOutcome.Grounded
                assertThat(grounded.citations).isEqualTo(grounded.citations.distinct())
                assertThat(grounded.citations).allMatch { it in evidence.citations }
            }
        }
    }

    private fun served(attempt: AnswerAttempt): AnswerResponse {
        assertThat(attempt).isInstanceOf(AnswerAttempt.Served::class.java)
        return (attempt as AnswerAttempt.Served).response()
    }
}
