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
        relevant: Boolean = hits.isNotEmpty(),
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
        val attempt = AnswerService(retrieve = { evidence }, chat = chat).answer(AnswerRequest(maybePrompt))

        val expected = AnswerAttempt.Served(
            evidence,
            AnswerEvidence.Grounded(
                embedModel = evidence.embedModel,
                chatModel = "fake-chat",
                answer = "Use Maybe / Option: absence is a value.",
                citations = evidence.citations,
            ),
        )
        assertThat(attempt).isEqualTo(expected)
    }

    @Test
    fun `an abstention never carries citations`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> """{"answer":"unknown","citations":[1]}""" }
        val evidence = retrieval()
        val attempt = AnswerService(retrieve = { evidence }, chat = chat).answer(AnswerRequest(maybePrompt))

        assertThat(attempt).isEqualTo(
            AnswerAttempt.Served(
                evidence,
                AnswerEvidence.InsufficientEvidence(
                    embedModel = evidence.embedModel,
                    chatModel = "fake-chat",
                    answer = AnswerService.INSUFFICIENT_ANSWER,
                ),
            ),
        )
    }

    @Test
    fun `an answer without a valid citation is insufficient evidence`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> """{"answer":"Maybe","citations":[9]}""" }
        val evidence = retrieval()
        val attempt = AnswerService(retrieve = { evidence }, chat = chat).answer(AnswerRequest(maybePrompt))

        assertThat(attempt).isEqualTo(
            AnswerAttempt.Served(
                evidence,
                AnswerEvidence.InsufficientEvidence(
                    embedModel = evidence.embedModel,
                    chatModel = "fake-chat",
                    answer = AnswerService.INSUFFICIENT_ANSWER,
                ),
            ),
        )
    }

    @Test
    fun `empty retrieval abstains without a model call`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> error("the model must not be called") }
        val evidence = retrieval(hits = emptyList())
        val service = AnswerService(retrieve = { evidence }, chat = chat)

        val attempt = service.answer(AnswerRequest("an unrelated question"))

        assertThat(attempt).isEqualTo(
            AnswerAttempt.Served(
                evidence,
                AnswerEvidence.InsufficientEvidence(
                    embedModel = evidence.embedModel,
                    chatModel = "fake-chat",
                    answer = AnswerService.INSUFFICIENT_ANSWER,
                ),
            ),
        )
        assertThat(chat.calls).isEmpty()
    }

    /**
     * The calibrated floor, read before the model: an out-of-domain question
     * (real queries: "What is the chemical symbol for gold?") is served code
     * chunks whose best similarity sits under the floor, so the answer lane
     * refuses without spending a call — the 2026-12-09 calibration flags
     * 49/51 such queries and 0/17 in-domain ones.
     */
    @Test
    fun `a retrieval under the confidence floor abstains without a model call`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> error("the model must not be called") }
        val evidence = retrieval(relevant = false)
        val service = AnswerService(retrieve = { evidence }, chat = chat)

        val attempt = service.answer(AnswerRequest("What is the chemical symbol for gold?"))

        assertThat(attempt).isEqualTo(
            AnswerAttempt.Served(
                evidence,
                AnswerEvidence.InsufficientEvidence(
                    embedModel = evidence.embedModel,
                    chatModel = "fake-chat",
                    answer = AnswerService.INSUFFICIENT_ANSWER,
                ),
            ),
        )
        assertThat(chat.calls).isEmpty()
    }

    @Test
    fun `malformed model output is an edge failure with its retrieval evidence`(): Unit = runBlocking {
        val chat = FakeChatProvider { _, _ -> "Maybe, without the JSON contract" }
        val evidence = retrieval()
        val service = AnswerService(retrieve = { evidence }, chat = chat)

        val attempt = service.answer(AnswerRequest(maybePrompt))

        assertThat(attempt).isEqualTo(
            AnswerAttempt.Failed(
                evidence,
                AnswerEvidence.InvalidModelOutput(
                    embedModel = evidence.embedModel,
                    chatModel = "fake-chat",
                    failure = "the answer model did not return JSON {answer, citations:[int]}",
                ),
            ),
        )
    }

    @Test
    fun `every grounded citation is a distinct member of the retrieved context`(): Unit = runBlocking {
        checkAll(100, Arb.list(Arb.int(-2..8), 0..10)) { numbers ->
            val evidence = retrieval()
            val encoded = numbers.joinToString(",")
            val chat = FakeChatProvider { _, _ -> """{"answer":"Maybe","citations":[$encoded]}""" }
            val attempt = AnswerService(retrieve = { evidence }, chat = chat).answer(AnswerRequest(maybePrompt))
            val validNumbers = numbers.filter { it in 1..evidence.hits.size }

            val expected = if (validNumbers.isEmpty()) {
                AnswerAttempt.Served(
                    evidence,
                    AnswerEvidence.InsufficientEvidence(
                        embedModel = evidence.embedModel,
                        chatModel = "fake-chat",
                        answer = AnswerService.INSUFFICIENT_ANSWER,
                    ),
                )
            } else {
                AnswerAttempt.Served(
                    evidence,
                    AnswerEvidence.Grounded(
                        embedModel = evidence.embedModel,
                        chatModel = "fake-chat",
                        answer = "Maybe",
                        citations = validNumbers.distinct().sorted().mapNotNull { evidence.citations.getOrNull(it - 1) },
                    ),
                )
            }
            assertThat(attempt).isEqualTo(expected)
        }
    }
}
