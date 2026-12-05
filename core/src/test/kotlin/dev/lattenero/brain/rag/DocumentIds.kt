package dev.lattenero.brain.rag

import dev.lattenero.brain.db.Database

/** The id of the document row a test just inserted, read through its unique uri. */
internal suspend fun Database.documentId(uri: String): Long = withConnection { conn ->
    conn.prepareStatement("SELECT id FROM documents WHERE uri = ?").use { ps ->
        ps.setString(1, uri)
        ps.executeQuery().use { rs ->
            require(rs.next()) { "document $uri was not inserted" }
            rs.getLong(1)
        }
    }
}
