package dev.lattenero.brain

import dev.lattenero.brain.config.ConfigException
import dev.lattenero.brain.db.MigrationException
import dev.lattenero.brain.db.MigrationFailure
import dev.lattenero.brain.db.classifyMigrationFailure
import dev.lattenero.brain.embeddings.ProviderUnavailable
import dev.lattenero.brain.memory.MemoryRequestException
import dev.lattenero.brain.rag.RagQueryException
import kotlinx.coroutines.CancellationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.sql.SQLException

/** The CLI and migration boundary classifiers: typed domains, unexpected bugs, cancellation. */
class EdgeFailuresTest {
    @Test
    fun `command classifier maps each domain and preserves unexpected failures`() {
        val cases = listOf(
            ConfigException("config") to CommandArea.CONFIG,
            MigrationException("migrate") to CommandArea.MIGRATE,
            ProviderUnavailable("embed") to CommandArea.EMBED,
            RagQueryException("query") to CommandArea.QUERY,
            MemoryRequestException("memory") to CommandArea.MEMORY,
            SQLException("database") to CommandArea.DATABASE,
        )
        cases.forEach { (error, expected) ->
            val classified = classifyCommandFailure(error)
            assertThat(classified.fold(domain = { it.area }, unexpected = { null })).isEqualTo(expected)
            assertThat(classified.fold(domain = { it.cause }, unexpected = { null })).isSameAs(error)
        }
        val bug = IllegalStateException("bug")
        val unexpected = classifyCommandFailure(bug)
        assertThat(unexpected.fold(domain = { null }, unexpected = { it.cause })).isSameAs(bug)
    }

    @Test
    fun `command classifier rethrows cancellation`() {
        assertThatThrownBy { classifyCommandFailure(CancellationException("stop")) }
            .hasMessage("stop")
    }

    @Test
    fun `migration classifier splits SQL failures from unexpected failures`() {
        val sql = SQLException("constraint")
        assertThat(classifyMigrationFailure(sql)).isEqualTo(MigrationFailure.Sql(sql))
        val bug = IllegalStateException("bug")
        assertThat(classifyMigrationFailure(bug)).isEqualTo(MigrationFailure.Unexpected(bug))
    }
}
