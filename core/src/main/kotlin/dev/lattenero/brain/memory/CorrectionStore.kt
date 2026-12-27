package dev.lattenero.brain.memory

import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.sq.Corrections
import kotlinx.serialization.Serializable
import java.time.OffsetDateTime

private const val WIRE_PENDING = "pending"
private const val WIRE_PROPOSED = "proposed"
private const val WIRE_NO_RULE = "no-rule"
private const val WIRE_ACCEPTED = "accepted"
private const val WIRE_REJECTED = "rejected"

/**
 * WHERE a correction stands in its short life: born [PENDING] at the bus
 * ingest, [PROPOSED] once the extractor landed a non-blank rule sentence,
 * then [ACCEPTED] or [REJECTED] by the owner — or closed by the machine at
 * [NO_RULE] when the words are blank or the degraded-attempt budget is spent.
 * Accepted, rejected and no-rule rows are closed forever (the write guards
 * make them final). The wire string rides [wire]; the database stores the wire.
 */
enum class CorrectionStatus(val wire: String) {
    PENDING(WIRE_PENDING),
    PROPOSED(WIRE_PROPOSED),
    NO_RULE(WIRE_NO_RULE),
    ACCEPTED(WIRE_ACCEPTED),
    REJECTED(WIRE_REJECTED);

    companion object {
        private val byWire: Map<String, CorrectionStatus> = entries.associateBy(CorrectionStatus::wire)

        /** Total on the stored wires; the five above are the only writers. */
        fun parse(wire: String): CorrectionStatus? = byWire[wire]
    }
}

/** One stored correction, newest-first in the CLI's review face. */
@Serializable
data class CorrectionRow(
    val id: String,
    val sid: String,
    val turn: String,
    val kind: String,
    val text: String,
    val candidate: String?,
    val status: String,
    val createdAt: String,
    val extractedAt: String?,
    val decidedAt: String?,
    val attempts: Int = 0,
)

/**
 * The corrections table's typed face (plan U8): ingest-or-ignore by bus
 * event id, the extraction stamp with its guarded status flip, the owner's
 * guarded decision, and the read surfaces the CLI reviews with. Every write
 * is idempotent — a replayed bus event or a repeated decide leaves the table
 * identical.
 */
class CorrectionStore(private val db: Database) {

    /** Insert-or-ignore; returns the rows landed (0 for a replayed event id). */
    // The parameters mirror the corrections table's columns one to one — that
    // is the whole point of an insert face, so the shape stays.
    @Suppress("LongParameterList")
    suspend fun insert(
        id: String,
        sid: String,
        turn: String,
        kind: String,
        text: String,
        createdAt: OffsetDateTime,
    ): Int = db.withDriver { brainDb ->
        brainDb.correctionsQueries.insertCorrection(id, sid, turn, kind, text, createdAt).value.toInt()
    }

    /** The worker's queue: pending rows with a blank candidate and attempts below [maxAttempts], oldest first. */
    suspend fun pending(limit: Int, maxAttempts: Int = CorrectionParams.DEFAULT_MAX_ATTEMPTS): List<CorrectionRow> =
        db.withDriver { brainDb ->
            brainDb.correctionsQueries
                .pendingForExtraction(maxAttempts = maxAttempts, lim = limit.toLong())
                .executeAsList().map(::row)
        }

    /**
     * The extraction stamp for a proposed candidate: candidate + extracted_at,
     * status flips pending -> proposed only when [candidate] is non-blank.
     * True when the flip happened. The worker's miss paths call
     * [markDegradedAttempt] or [parkNoRule], never this on a miss.
     */
    suspend fun markExtracted(id: String, candidate: String, at: OffsetDateTime): Boolean {
        val trimmed = candidate.trim()
        val updated = db.withDriver { brainDb ->
            brainDb.correctionsQueries.markExtracted(candidate = trimmed, extractedAt = at, id = id).value
        }
        return updated > 0 && trimmed.isNotEmpty()
    }

    /**
     * Records one degraded extraction on a pending row: bumps `attempts`,
     * sets `candidate = ''` and `extracted_at`, and parks to `'no-rule'` when
     * the bumped count reaches [maxAttempts]. True when a pending row moved.
     */
    suspend fun markDegradedAttempt(id: String, at: OffsetDateTime, maxAttempts: Int): Boolean {
        val updated = db.withDriver { brainDb ->
            brainDb.correctionsQueries
                .markDegradedAttempt(extractedAt = at, maxAttempts = maxAttempts, id = id).value
        }
        return updated > 0
    }

    /**
     * Closes a pending row with no rule to extract (blank input text) at
     * status `'no-rule'`, keeping its words and row intact. True when flipped.
     */
    suspend fun parkNoRule(id: String, at: OffsetDateTime): Boolean {
        val updated = db.withDriver { brainDb ->
            brainDb.correctionsQueries.parkNoRule(extractedAt = at, id = id).value
        }
        return updated > 0
    }

    /**
     * The owner's decision: accepted | rejected only (any other status
     * updates zero rows — the query's own guard), only from pending |
     * proposed. True when the row flipped; false is the honest "cannot
     * decide this id" (unknown id, already decided, or invalid status).
     */
    suspend fun decide(id: String, status: CorrectionStatus, at: OffsetDateTime): Boolean =
        db.withDriver { brainDb ->
            brainDb.correctionsQueries.decide(status = status.wire, decidedAt = at, id = id).value > 0
        }

    suspend fun listRecent(limit: Int): List<CorrectionRow> = db.withDriver { brainDb ->
        brainDb.correctionsQueries.listRecent(limit.toLong()).executeAsList().map(::row)
    }

    suspend fun countByStatus(): Map<String, Long> = db.withDriver { brainDb ->
        brainDb.correctionsQueries.countByStatus().executeAsList()
            .associate { it.status to it.n }
    }

    suspend fun byId(id: String): CorrectionRow? = db.withDriver { brainDb ->
        brainDb.correctionsQueries.byId(id).executeAsOneOrNull()?.let(::row)
    }

    private fun row(it: Corrections): CorrectionRow = CorrectionRow(
        id = it.id,
        sid = it.sid,
        turn = it.turn,
        kind = it.kind,
        text = it.text,
        candidate = it.candidate,
        status = it.status,
        createdAt = it.created_at.toString(),
        extractedAt = it.extracted_at?.toString(),
        decidedAt = it.decided_at?.toString(),
        attempts = it.attempts,
    )
}
