package dev.lattenero.brain.http

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/**
 * The handler law of the HTTP routes: the handler's typed failure answers a
 * 400 carrying its message (the hint when it has none), but a cancellation
 * propagates — a cancelled route must never answer a misleading 400 — and
 * any other exception is a bug, not a bad request.
 */
class RunOrBadRequestTest {
    @Test
    fun `a cancellation propagates and never answers a 400`() {
        assertThatThrownBy {
            runBlocking {
                runIllegalArgumentOrBadRequest(
                    "bad request",
                    badRequest = { reason -> fail<Unit>("a cancelled route must not answer a 400: $reason") },
                ) { throw CancellationException("client gone") }
            }
        }.hasMessage("client gone")
    }

    @Test
    fun `the typed failure answers the 400 with its message, the hint as fallback`() {
        runBlocking {
            val answered = mutableListOf<String>()
            runIllegalArgumentOrBadRequest("bad globs", badRequest = { answered += it }) {
                throw IllegalArgumentException("glob must exist")
            }
            runIllegalArgumentOrBadRequest("bad globs", badRequest = { answered += it }) {
                throw IllegalArgumentException()
            }
            assertThat(answered).containsExactly("glob must exist", "bad globs")
        }
    }

    @Test
    fun `another exception is not a bad request and rethrows`() {
        assertThatThrownBy {
            runBlocking {
                runIllegalArgumentOrBadRequest(
                    "bad request",
                    badRequest = { reason -> fail<Unit>("must not answer a 400: $reason") },
                ) { throw IllegalStateException("a bug") }
            }
        }.hasMessage("a bug")
    }

    @Test
    fun `a handler that runs is untouched`() {
        runBlocking {
            var ran = false
            runIllegalArgumentOrBadRequest("bad request", badRequest = { fail<Unit>(it) }) {
                ran = true
            }
            assertThat(ran).isTrue()
        }
    }
}
