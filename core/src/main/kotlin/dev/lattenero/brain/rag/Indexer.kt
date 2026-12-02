package dev.lattenero.brain.rag

import kap.Kap
import kap.KapTypeSafe
import kap.andThen
import kap.evalGraph
import kap.map
import kap.traced
import kap.traverseSettled
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import kotlin.time.TimeSource

private val log = LoggerFactory.getLogger("agent-brain.index")

@Serializable
data class IndexFailure(val uri: String, val reason: String)

@Serializable
data class PhaseStat(val count: Long, val failures: Long, val totalMs: Long)

@Serializable
data class IndexReport(
    val documents: Int,
    val indexed: Int,
    val unchanged: Int,
    val failed: List<IndexFailure>,
    val pruned: Int,
    val chunks: Int,
    val embedCalls: Int,
    val skipped: List<String>,
    val durationMs: Long,
    val embedModel: String,
    val phases: Map<String, PhaseStat>,
)

/**
 * One document is one KAP graph: upsert (phase 1) → chunk + embed batches
 * in bounded parallel (phase 2) → replace its chunks in one transaction
 * (phase 3); an unchanged document short-circuits after phase 1. Documents
 * run with bounded parallelism under `traverseSettled`, so one failing
 * document is reported, not fatal for the rest (CONVERT discipline).
 */
class Indexer(
    private val store: RagStore,
    private val embed: EmbedPipeline,
    private val tracer: CountingTracer,
    private val chunker: Chunker = Chunker(),
    private val docConcurrency: Int = 2,
    // /tests/ is pruned everywhere (ADR-009's hygiene): a hub test file ranked
    // first on a QuickCheck question — test trees are for tests, not the corpus.
    private val corpus: Corpus = Corpus(prunedPathParts = listOf("/tests/")),
) {

    sealed interface Outcome {
        val uri: String

        data class Unchanged(override val uri: String) : Outcome
        data class Indexed(override val uri: String, val chunks: Int, val batches: Int) : Outcome

        /** A document that chunks to nothing (title-only or empty): the upsert is rolled back, never stored. */
        data class Empty(override val uri: String) : Outcome
    }

    /**
     * [force] re-embeds an unchanged document. It exists for an embedding
     * convention change (the nomic task prefixes): the content sha is the
     * same, but the vectors must be rebuilt.
     */
    fun indexDocument(doc: Corpus.Document, force: Boolean = false): Kap<Outcome> =
        Kap { store.upsertDocument(doc.source, doc.uri, doc.title, doc.content, doc.sha) }
            .traced(PHASE_UPSERT, tracer)
            .andThen { upsert ->
                when (upsert) {
                    is RagStore.Upsert.Unchanged ->
                        if (force) indexChunks(doc, upsert.docId) else Kap.of(Outcome.Unchanged(doc.uri))
                    is RagStore.Upsert.Changed -> indexChunks(doc, upsert.docId)
                }
            }

    private fun indexChunks(doc: Corpus.Document, docId: Long): Kap<Outcome> {
        val chunks = chunker.chunk(doc.title, doc.content)
        if (chunks.isEmpty()) {
            // Storing a document no query can ever reach is dead weight in the corpus.
            return Kap { store.deleteDocument(docId) }.traced(PHASE_STORE, tracer)
                .map { Outcome.Empty(doc.uri) }
        }
        val card = DocCard.from(doc.title, doc.content, chunker)
        val inputs = listOf(card.text) + chunks.map { it.content }
        val batches = (inputs.size + embed.batchSize - 1) / embed.batchSize
        return embed.embedAll(inputs.map { RagEmbeddingText.document(embed.model, it) })
            .map { vectors ->
                val rows = chunks.zip(vectors.drop(1)) { c, v -> RagStore.ChunkRow(c.ordinal, c.heading, c.content, v) }
                rows to RagStore.DocumentCardRow(card.text, vectors.first())
            }
            .andThen { (rows, cardRow) ->
                Kap { store.replaceChunks(docId, embed.model, rows, cardRow) }.traced(PHASE_STORE, tracer)
            }
            .map { Outcome.Indexed(doc.uri, chunks.size, batches) }
    }

    /** Indexing and pruning touch disjoint rows, so the typed builder runs them as two parallel phases. */
    @KapTypeSafe
    data class Run(val outcomes: List<Result<Outcome>>, val pruned: Int)

    /** Indexes the documents; `pruneKept` maps a source glob to the uris that still exist under it. */
    suspend fun index(
        documents: List<Corpus.Document>,
        skipped: List<String> = emptyList(),
        pruneKept: Map<String, List<String>> = emptyMap(),
        force: Boolean = false,
    ): IndexReport {
        val mark = TimeSource.Monotonic.markNow()
        val run = kap(::Run)
            .with(IndexerRunKap.outcomes from documents.traverseSettled(docConcurrency) { indexDocument(it, force) })
            .with { pruned from prune(pruneKept) }
            .evalGraph()
        val results = run.outcomes
        var indexed = 0
        var unchanged = 0
        var chunks = 0
        var embedCalls = 0
        val failed = ArrayList<IndexFailure>()
        val skippedAll = ArrayList<String>(skipped)
        results.zip(documents).forEach { (result, doc) ->
            result.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is Outcome.Unchanged -> unchanged += 1
                        is Outcome.Indexed -> {
                            indexed += 1
                            chunks += outcome.chunks
                            embedCalls += outcome.batches
                        }
                        is Outcome.Empty -> skippedAll += "${outcome.uri}: no chunks (title-only or empty)"
                    }
                },
                onFailure = { error ->
                    log.warn("index failed for {}: {}: {}", doc.uri, error::class.simpleName, error.message)
                    failed += IndexFailure(doc.uri, "${error::class.simpleName}: ${error.message}")
                },
            )
        }
        return IndexReport(
            documents = documents.size,
            indexed = indexed,
            unchanged = unchanged,
            failed = failed,
            pruned = run.pruned,
            chunks = chunks,
            embedCalls = embedCalls,
            skipped = skippedAll,
            durationMs = mark.elapsedNow().inWholeMilliseconds,
            embedModel = embed.model,
            phases = tracer.phases.mapValues { (_, p) ->
                val counters = p.snapshot()
                PhaseStat(counters.count, counters.failures, counters.totalMillis)
            },
        )
    }

    suspend fun indexGlobs(globs: List<String>, force: Boolean = false): IndexReport {
        val scan = corpus.scan(globs)
        val kept = globs.associateWith { glob -> scan.documents.filter { it.source == glob }.map { it.uri } }
        return index(scan.documents, scan.skipped, kept, force)
    }

    private suspend fun prune(pruneKept: Map<String, List<String>>): Int {
        var pruned = 0
        for ((source, kept) in pruneKept) pruned += store.deleteDocumentsNotIn(source, kept)
        return pruned
    }

    companion object {
        const val PHASE_UPSERT = "upsert"
        const val PHASE_STORE = "store"
    }
}
