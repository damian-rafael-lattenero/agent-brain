package dev.lattenero.brain.http

import kap.ProcessHandle
import kap.ProcessName
import kap.RestartCount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * /health's worker face is a pure projection of the kap handle: a dead loop's
 * heartbeat age grows without bound, a disabled heartbeat reports INFINITE
 * (never a fake zero), and the restart count is the one kap performed.
 */
class WorkerHealthTest {
    private class FakeHandle(
        override val name: ProcessName,
        restarts: Int,
        private val age: Duration,
    ) : ProcessHandle<Unit> {
        override val restarts: StateFlow<RestartCount> = MutableStateFlow(RestartCount(restarts))
        override val isAlive: Boolean = true
        override fun stop() = Unit
        override suspend fun await() = Unit
        override fun heartbeatAge(): Duration = age
    }

    @Test
    fun `the face is the handle's name, restart count and heartbeat age`() {
        val health = workerHealth(FakeHandle(ProcessName("memory-worker"), 2, 250.milliseconds))
        assertThat(health.name).isEqualTo("memory-worker")
        assertThat(health.restarts).isEqualTo(2)
        assertThat(health.heartbeatAgeMs).isEqualTo(250)
    }

    @Test
    fun `a disabled heartbeat reports the infinite age, never a fake zero`() {
        val health = workerHealth(FakeHandle(ProcessName("correction-worker"), 0, Duration.INFINITE))
        assertThat(health.heartbeatAgeMs).isEqualTo(Long.MAX_VALUE)
    }
}
