package dev.lattenero.brain.db

import java.sql.Connection

/**
 * The ONE transaction bracket (plan B1): commit on success, rollback on failure
 * or cancellation, autocommit restored in every case. Cancellation is rethrown
 * first and unchanged; no coroutine failure is ever converted into a value.
 *
 * Law (pinned by `InTransactionTest`): a failing statement rolls back, a
 * succeeding one commits, and `autoCommit` is `true` again on success,
 * failure and cancel alike.
 */
fun <T> Connection.inTransaction(block: (Connection) -> T): T {
    autoCommit = false
    try {
        val outcome = runCatching { block(this).also { commit() } }
        outcome.exceptionOrNull()?.let { rollback() }
        return outcome.getOrThrow()
    } finally {
        autoCommit = true
    }
}

/** [Connection.inTransaction] on a pooled connection. */
suspend fun <T> Database.inTransaction(block: (Connection) -> T): T =
    withConnection { it.inTransaction(block) }
