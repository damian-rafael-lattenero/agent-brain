package dev.lattenero.brain.embeddings

import kap.CircuitBreakerOpenException
import kap.KapTimeoutException
import kap.Timeout
import kotlinx.coroutines.CancellationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/** The provider failure ADT: one classifier at the edge, one exhaustive fold. */
class ProviderFailureTest {
    @Test
    fun `the classifier maps each failure kind to its ADT case`() {
        val timeout = KapTimeoutException(Timeout(1.seconds))
        assertThat(classifyProviderFailure(timeout)).isEqualTo(ProviderFailure.TimedOut(timeout))

        val io = IOException("down")
        assertThat(classifyProviderFailure(io)).isEqualTo(ProviderFailure.Transport(io))

        val open = CircuitBreakerOpenException()
        assertThat(classifyProviderFailure(open)).isEqualTo(ProviderFailure.BreakerOpen(open))

        val delegate = ProviderUnavailable("overloaded")
        assertThat(classifyProviderFailure(delegate)).isEqualTo(ProviderFailure.Delegate(delegate))

        val bug = IllegalStateException("bug")
        assertThat(classifyProviderFailure(bug)).isEqualTo(ProviderFailure.Unexpected(bug))
    }

    @Test
    fun `fold dispatches to the matching case and the unexpected base case`() {
        val failure = classifyProviderFailure(IllegalStateException("bug"))
        val reason: String = failure.fold(
            timedOut = { "timeout" },
            transport = { "transport" },
            breakerOpen = { "breaker" },
            delegate = { "delegate" },
            unexpected = { it.reason },
        )
        assertThat(reason).isEqualTo("bug")
    }

    @Test
    fun `foldDefault routes every case through base unless overridden`() {
        val timeout = classifyProviderFailure(KapTimeoutException(Timeout(1.seconds)))
        assertThat(timeout.foldDefault(base = { "base" })).isEqualTo("base")

        val open = classifyProviderFailure(CircuitBreakerOpenException())
        assertThat(open.foldDefault(base = { "base" }, breakerOpen = { "breaker" })).isEqualTo("breaker")

        val transport = classifyProviderFailure(IOException("down"))
        assertThat(transport.foldDefault(base = { "base" }, transport = { "transport" })).isEqualTo("transport")
    }

    @Test
    fun `a case without a message still carries its cause text`() {
        val failure = classifyProviderFailure(IllegalStateException())
        assertThat(failure.reason).contains("IllegalStateException")
    }

    @Test
    fun `transience follows the failure case and the delegate flag`() {
        assertThat(classifyProviderFailure(KapTimeoutException(Timeout(1.seconds))).isTransient).isTrue()
        assertThat(classifyProviderFailure(IOException("down")).isTransient).isTrue()
        assertThat(classifyProviderFailure(CircuitBreakerOpenException()).isTransient).isTrue()
        assertThat(classifyProviderFailure(ProviderUnavailable("overloaded")).isTransient).isTrue()
        assertThat(classifyProviderFailure(ProviderException("bad key")).isTransient).isFalse()
        assertThat(classifyProviderFailure(IllegalStateException("bug")).isTransient).isFalse()
    }

    @Test
    fun `cancellation is never classified into a failure case`() {
        assertThatThrownBy { classifyProviderFailure(CancellationException("stop")) }
            .hasMessage("stop")
    }
}
