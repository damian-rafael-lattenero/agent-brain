package dev.lattenero.brain

import dev.lattenero.brain.config.ConfigException
import dev.lattenero.brain.db.MigrationException
import dev.lattenero.brain.embeddings.ProviderException
import dev.lattenero.brain.memory.MemoryRequestException
import dev.lattenero.brain.rag.RagQueryException
import kotlinx.coroutines.CancellationException
import java.sql.SQLException

/** The CLI command an expected failure belongs to; [label] is its stderr prefix. */
enum class CommandArea {
    CONFIG,
    MIGRATE,
    EMBED,
    QUERY,
    MEMORY,
    DATABASE,
    ;

    val label: String get() = name.lowercase()
}

/** The CLI's typed failure vocabulary; unexpected throwables rethrow their cause. */
sealed interface CommandFailure {
    val cause: Throwable

    fun <R> fold(domain: (Domain) -> R, unexpected: (Unexpected) -> R): R

    data class Domain(val area: CommandArea, override val cause: Exception) : CommandFailure {
        override fun <R> fold(domain: (Domain) -> R, unexpected: (Unexpected) -> R): R = domain(this)
    }

    data class Unexpected(override val cause: Throwable) : CommandFailure {
        override fun <R> fold(domain: (Domain) -> R, unexpected: (Unexpected) -> R): R = unexpected(this)
    }
}

/** The one typed catch ladder at the CLI boundary; cancellation propagates. */
@Suppress("TooGenericExceptionCaught")
fun classifyCommandFailure(error: Throwable): CommandFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: ConfigException) {
    CommandFailure.Domain(CommandArea.CONFIG, e)
} catch (e: MigrationException) {
    CommandFailure.Domain(CommandArea.MIGRATE, e)
} catch (e: ProviderException) {
    CommandFailure.Domain(CommandArea.EMBED, e)
} catch (e: RagQueryException) {
    CommandFailure.Domain(CommandArea.QUERY, e)
} catch (e: MemoryRequestException) {
    CommandFailure.Domain(CommandArea.MEMORY, e)
} catch (e: SQLException) {
    CommandFailure.Domain(CommandArea.DATABASE, e)
} catch (e: Throwable) {
    CommandFailure.Unexpected(e)
}
