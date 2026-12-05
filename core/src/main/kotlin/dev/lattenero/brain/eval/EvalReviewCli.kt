package dev.lattenero.brain.eval

import dev.lattenero.brain.config.Config
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.Migrator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.time.OffsetDateTime

private const val EXIT_OK = 0
private const val EXIT_FAIL = 1

@Serializable
private data class ReviewImportReport(
    val applied: Int,
    val alreadyDecided: Int,
    val unknown: Int,
    val blank: Int,
)

/**
 * `eval review pending|export|import`: the owner's adjudication surface.
 * Database-only, like `eval latest`: no Brain, provider or model is built.
 */
internal fun evalReview(args: List<String>): Int {
    val sub = args.firstOrNull() ?: return fail("usage: eval review pending|export|import [PATH]")
    val config = Config.load()
    return Database(config).use { db ->
        runBlocking {
            Migrator(db, config.embedDim).apply()
            val store = EvalReviewStore(db)
            when (sub) {
                "pending" -> reviewPending(store, args)
                "export" -> reviewExport(store, args)
                "import" -> reviewImport(store, args)
                else -> fail("eval review: unknown subcommand '$sub'")
            }
        }
    }
}

private suspend fun reviewPending(store: EvalReviewStore, args: List<String>): Int {
    val limit = limitOf(args) ?: return fail(LIMIT_ERROR)
    val rows = store.pending(limit)
    println(EvalReviewDocuments.json.encodeToString(ListSerializer(EvalReviewItem.serializer()), rows))
    return EXIT_OK
}

private suspend fun reviewExport(store: EvalReviewStore, args: List<String>): Int {
    val setup = pathAndLimit(args) ?: return fail(EXPORT_USAGE)
    val rows = store.pending(setup.limit)
    Files.writeString(Path.of(setup.path), EvalReviewDocuments.export(rows))
    println(
        buildJsonObject {
            put("exported", rows.size)
            put("path", setup.path)
        },
    )
    return EXIT_OK
}

private suspend fun reviewImport(store: EvalReviewStore, args: List<String>): Int {
    val path = pathOf(args) ?: return fail("eval review: usage: eval review import PATH")
    val parsed = EvalReviewDocuments.parse(Files.readString(Path.of(path)))
    return if (!parsed.valid) {
        parsed.errors.forEach { System.err.println("eval review import: $it") }
        fail("eval review: no decisions applied; fix every error first")
    } else {
        val at = OffsetDateTime.now()
        val outcomes = parsed.decisions.map { decision ->
            store.decide(decision.runId, decision.caseId, decision.label, at)
        }
        val report = ReviewImportReport(
            applied = outcomes.count { it == ReviewDecisionOutcome.Applied },
            alreadyDecided = outcomes.count { it == ReviewDecisionOutcome.AlreadyDecided },
            unknown = outcomes.count { it == ReviewDecisionOutcome.Unknown },
            blank = parsed.blank,
        )
        println(EvalReviewDocuments.json.encodeToString(ReviewImportReport.serializer(), report))
        EXIT_OK
    }
}

private const val LIMIT_ERROR = "eval review: --limit must be between 1 and ${EvalReviewStore.MAX_LIMIT}"
private const val EXPORT_USAGE = "eval review: usage: eval review export PATH [--limit N], $LIMIT_ERROR"

private data class PathAndLimit(val path: String, val limit: Int)

private fun pathOf(args: List<String>): String? = args.drop(1).firstOrNull { !it.startsWith("--") }

private fun pathAndLimit(args: List<String>): PathAndLimit? {
    val path = pathOf(args)
    val limit = limitOf(args)
    return if (path == null || limit == null) null else PathAndLimit(path, limit)
}

private fun limitOf(args: List<String>): Int? =
    (args.optionValue("--limit")?.toIntOrNull() ?: EvalReviewStore.MAX_LIMIT)
        .takeIf { it in 1..EvalReviewStore.MAX_LIMIT }

private fun fail(message: String): Int {
    System.err.println(message)
    return EXIT_FAIL
}

private fun List<String>.optionValue(flag: String): String? {
    val index = indexOf(flag)
    return if (index >= 0) getOrNull(index + 1) else null
}
