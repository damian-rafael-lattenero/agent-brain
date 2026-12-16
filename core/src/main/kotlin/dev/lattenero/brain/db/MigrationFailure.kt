package dev.lattenero.brain.db

import kotlinx.coroutines.CancellationException
import java.sql.SQLException

/** A migration failure classified at the SQL edge; unexpected throwables keep their identity. */
sealed interface MigrationFailure {
    val cause: Throwable

    fun <R> fold(sql: (Sql) -> R, unexpected: (Unexpected) -> R): R

    data class Sql(override val cause: SQLException) : MigrationFailure {
        override fun <R> fold(sql: (Sql) -> R, unexpected: (Unexpected) -> R): R = sql(this)
    }

    data class Unexpected(override val cause: Throwable) : MigrationFailure {
        override fun <R> fold(sql: (Sql) -> R, unexpected: (Unexpected) -> R): R = unexpected(this)
    }
}

/** The one typed catch ladder at the migration SQL edge; cancellation propagates. */
@Suppress("TooGenericExceptionCaught")
fun classifyMigrationFailure(error: Throwable): MigrationFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: SQLException) {
    MigrationFailure.Sql(e)
} catch (e: Throwable) {
    MigrationFailure.Unexpected(e)
}
