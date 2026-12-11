package dev.lattenero.brain.rag

import kap.Concurrency
import kap.Kap
import kap.KapTypeSafe
import kap.andThen
import kap.evalGraph
import kap.map
import kap.peek
import kap.recoverWith
import kap.traced
import kap.traverseSettled
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import kotlin.time.TimeSource

private val log = LoggerFactory.getLogger("agent-brain.index")

/** One observable event per finished document; the index CLI's stdout follows these lines live. */
private fun logOutcome(outcome: Indexer.Outcome) {
    outcome.fold(
        unchanged = { log.debug("index-unchanged uri={}", it.uri) },
        indexed = {
            log.info(
                "index-complete uri={} chunks={} context={}",
                it.uri,
                it.chunks,
                it.contextOrigin?.wire ?: "none",
            )
        },
        empty = { log.warn("index-empty uri={}", it.uri) },
    )
}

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
    val contextsGenerated: Int = 0,
    val contextFallbacks: Int = 0,
    val contextsReused: Int = 0,
    val contextModel: String? = null,
    val questionsIncluded: Int = 0,
    val questionsGenerated: Int = 0,
    val questionsReused: Int = 0,
    val questionsModel: String? = null,
)

/**
 * One document is one KAP graph: upsert (phase 1) → chunk + embed batches
 * in bounded parallel (phase 2) → replace its chunks in one transaction
 * (phase 3); an unchanged document short-circuits after phase 1. Documents
 * run with bounded parallelism under `traverseSettled`, so one failing
 * document is reported, not fatal for the rest (CONVERT discipline).
 */
data class IndexerOptions(
    val chunker: Chunker = Chunker(),
    val docConcurrency: Int = 2,
    val contextualizer: ChunkContextualizer? = null,
    val questions: DocQuestionsGenerator? = null,
    // /tests/ is pruned everywhere (ADR-009's hygiene): a hub test file ranked
    // first on a QuickCheck question — test trees are for tests, not the corpus.
    val corpus: Corpus = Corpus(prunedPathParts = listOf("/tests/")),
)

class Indexer(
    private val store: RagStore,
    private val embed: EmbedPipeline,
    private val tracer: CountingTracer,
    private val options: IndexerOptions = IndexerOptions(),
) {
    private val chunker: Chunker get() = options.chunker
    private val docConcurrency: Int get() = options.docConcurrency
    private val contextualizer: ChunkContextualizer? get() = options.contextualizer
    private val questionsGenerator: DocQuestionsGenerator? get() = options.questions
    private val corpus: Corpus get() = options.corpus

    sealed interface Outcome {
        val uri: String
        fun <R> fold(unchanged: (Unchanged) -> R, indexed: (Indexed) -> R, empty: (Empty) -> R): R

        data class Unchanged(override val uri: String) : Outcome {
            override fun <R> fold(unchanged: (Unchanged) -> R, indexed: (Indexed) -> R, empty: (Empty) -> R): R =
                unchanged(this)
        }

        data class Indexed(
            override val uri: String,
            val chunks: Int,
            val batches: Int,
            val contextOrigin: ContextOrigin? = null,
            val contextReused: Boolean = false,
            val questions: Int = 0,
            val questionsReused: Boolean = false,
        ) : Outcome {
            override fun <R> fold(unchanged: (Unchanged) -> R, indexed: (Indexed) -> R, empty: (Empty) -> R): R =
                indexed(this)
        }

        /** A document that chunks to nothing (title-only or empty): the upsert is rolled back, never stored. */
        data class Empty(override val uri: String) : Outcome {
            override fun <R> fold(unchanged: (Unchanged) -> R, indexed: (Indexed) -> R, empty: (Empty) -> R): R =
                empty(this)
        }
    }

    /** A context that either came from the durable cache or was computed in this run. */
    private data class ContextSlot(val value: DocumentContext?, val reused: Boolean)

    /** A question set that either came from the durable cache or was computed in this run. */
    private data class QuestionSlot(val value: DocumentQuestions?, val reused: Boolean)

    private fun cachedQuestionsFor(doc: Corpus.Document, docId: Long): Kap<DocumentQuestions?> =
        questionsGenerator?.let { generator ->
            Kap { store.documentQuestions(docId, generator.modelFor(doc)) }
        } ?: Kap.of(null)

    /**
     * [force] re-embeds an unchanged document. It exists for an embedding
     * convention change (the nomic task prefixes): the content sha is the
     * same, but the vectors must be rebuilt.
     */
    fun indexDocument(doc: Corpus.Document, force: Boolean = false): Kap<Outcome> =
        Kap { store.upsertDocument(doc.source, doc.uri, doc.title, doc.content, doc.sha) }
            .traced(PHASE_UPSERT, tracer)
            .andThen { upsert ->
                upsert.fold(
                    unchanged = {
                        if (force) {
                            cachedQuestionsFor(doc, it.docId).andThen { cached ->
                                indexChunks(doc, it.docId, reuseContext = true, cachedQuestions = cached)
                            }
                        } else {
                            Kap.of(Outcome.Unchanged(doc.uri))
                        }
                    },
                    changed = {
                        cachedQuestionsFor(doc, it.docId).andThen { cached ->
                            indexChunks(doc, it.docId, reuseContext = false, cachedQuestions = cached)
                        }
                    },
                )
            }
            .recoverWith { error ->
                log.warn("index-failed uri={} reason={}", doc.uri, error.message ?: error.toString())
                Kap.failed(error)
            }
            .peek { outcome -> logOutcome(outcome) }

    private fun indexChunks(
        doc: Corpus.Document,
        docId: Long,
        reuseContext: Boolean,
        cachedQuestions: DocumentQuestions?,
    ): Kap<Outcome> {
        val markdown = Chunker.isMarkdown(doc.uri)
        val chunks = chunker.chunk(doc.title, doc.content, markdown)
        if (chunks.isEmpty()) {
            // Storing a document no query can ever reach is dead weight in the corpus.
            return Kap { store.deleteDocument(docId) }.traced(PHASE_STORE, tracer)
                .map { Outcome.Empty(doc.uri) }
        }
        val baseCard = DocCard.from(doc.title, doc.content, chunker, markdown)
        val cached: Kap<DocumentContext?> = if (reuseContext) {
            contextualizer?.let { c -> Kap { store.documentContext(docId, c.model) } } ?: Kap.of(null)
        } else {
            Kap.of(null)
        }
        val context: Kap<ContextSlot> = cached.andThen { stored ->
            stored?.let { Kap.of(ContextSlot(it, reused = true)) }
                ?: contextualizer?.generate(doc, baseCard)?.map { ContextSlot(it, reused = false) }
                ?: Kap.of(ContextSlot(null, reused = false))
        }
        val generator = questionsGenerator
        val questions: Kap<QuestionSlot> = when {
            cachedQuestions != null -> Kap.of(QuestionSlot(cachedQuestions, reused = true))
            generator != null -> generator.generate(doc).map { QuestionSlot(it, reused = false) }
            else -> Kap.of(QuestionSlot(null, reused = false))
        }
        return questions.andThen { questionSlot ->
            context.andThen { slot ->
                val generated = slot.value
                val card = DocCard.from(doc.title, doc.content, chunker, markdown, questionSlot.value?.text)
                val representations = chunks.map { chunk ->
                    generated?.text?.let { "$it\n\n${chunk.content}" } ?: chunk.content
                }
                val inputs = listOf(card.text) + representations
                val batches = (inputs.size + embed.batchSize - 1) / embed.batchSize
                embed.embedAll(inputs.map { RagEmbeddingText.document(embed.model, it) })
                    .map { vectors ->
                        val rows = chunks.zip(vectors.drop(1)) { chunk, vector ->
                            RagStore.ChunkRow(chunk.ordinal, chunk.heading, chunk.content, vector, generated?.text)
                        }
                        rows to RagStore.DocumentCardRow(card.text, vectors.first())
                    }
                    .andThen { (rows, cardRow) ->
                        Kap {
                            store.replaceChunks(docId, embed.model, rows, cardRow, generated, questionSlot.value)
                        }.traced(PHASE_STORE, tracer)
                    }
                    .map {
                        Outcome.Indexed(
                            doc.uri,
                            chunks.size,
                            batches,
                            generated?.origin,
                            contextReused = slot.reused,
                            questions = questionSlot.value?.text?.lines()?.count() ?: 0,
                            questionsReused = questionSlot.reused,
                        )
                    }
            }
        }
    }

    /** Indexing and pruning touch disjoint rows, so the typed builder runs them as two parallel phases. */
    @KapTypeSafe
    data class Run(val outcomes: List<Result<Outcome>>, val pruned: Int)

    /** The immutable index receipt accumulated by one fold; no counter is mutable state. */
    private data class Tally(
        val indexed: Int = 0,
        val unchanged: Int = 0,
        val chunks: Int = 0,
        val embedCalls: Int = 0,
        val failed: List<IndexFailure> = emptyList(),
        val skipped: List<String>,
        val contextsGenerated: Int = 0,
        val contextFallbacks: Int = 0,
        val contextsReused: Int = 0,
        val questionsIncluded: Int = 0,
        val questionsGenerated: Int = 0,
        val questionsReused: Int = 0,
    ) {
        fun with(outcome: Outcome): Tally = outcome.fold(
            unchanged = { copy(unchanged = unchanged + 1) },
            indexed = {
                val embedded = copy(
                    indexed = indexed + 1,
                    chunks = chunks + it.chunks,
                    embedCalls = embedCalls + it.batches,
                    contextsReused = contextsReused + if (it.contextReused) 1 else 0,
                    questionsIncluded = questionsIncluded + if (it.questions > 0) 1 else 0,
                    questionsGenerated = questionsGenerated +
                        if (it.questions > 0 && !it.questionsReused) 1 else 0,
                    questionsReused = questionsReused + if (it.questionsReused) 1 else 0,
                )
                when (it.contextOrigin) {
                    ContextOrigin.GENERATED -> embedded.copy(
                        contextsGenerated = contextsGenerated + if (it.contextReused) 0 else 1,
                    )
                    ContextOrigin.FALLBACK -> embedded.copy(
                        contextFallbacks = contextFallbacks + if (it.contextReused) 0 else 1,
                    )
                    null -> embedded
                }
            },
            empty = { copy(skipped = skipped + "${it.uri}: no chunks (title-only or empty)") },
        )
    }

    /** Indexes the documents; `pruneKept` maps a source glob to the uris that still exist under it. */
    suspend fun index(
        documents: List<Corpus.Document>,
        skipped: List<String> = emptyList(),
        pruneKept: Map<String, List<String>> = emptyMap(),
        force: Boolean = false,
    ): IndexReport {
        val mark = TimeSource.Monotonic.markNow()
        val run = kap(::Run)
            .with(
                IndexerRunKap.outcomes from
                    documents.traverseSettled(Concurrency(docConcurrency)) { indexDocument(it, force) },
            )
            .with { pruned from prune(pruneKept) }
            .evalGraph()
        val results = run.outcomes
        val tally = results.zip(documents).fold(Tally(skipped = skipped)) { counts, (result, doc) ->
            result.fold(
                onSuccess = { counts.with(it) },
                onFailure = { error ->
                    log.warn("index failed for {}: {}", doc.uri, error.toString())
                    counts.copy(
                        failed = counts.failed + IndexFailure(doc.uri, error.toString()),
                    )
                },
            )
        }
        val report = IndexReport(
            documents = documents.size,
            indexed = tally.indexed,
            unchanged = tally.unchanged,
            failed = tally.failed,
            pruned = run.pruned,
            chunks = tally.chunks,
            embedCalls = tally.embedCalls,
            skipped = tally.skipped,
            durationMs = mark.elapsedNow().inWholeMilliseconds,
            embedModel = embed.model,
            phases = tracer.phases.mapValues { (_, p) ->
                val counters = p.snapshot()
                PhaseStat(counters.count, counters.failures, counters.totalMillis)
            },
            contextsGenerated = tally.contextsGenerated,
            contextFallbacks = tally.contextFallbacks,
            contextsReused = tally.contextsReused,
            contextModel = contextualizer?.model,
            questionsIncluded = tally.questionsIncluded,
            questionsGenerated = tally.questionsGenerated,
            questionsReused = tally.questionsReused,
            questionsModel = questionsGenerator?.model,
        )
        store.recordIndexRun(report)
        return report
    }

    suspend fun indexGlobs(
        globs: List<String>,
        force: Boolean = false,
        extraPrunedPathParts: List<String> = emptyList(),
    ): IndexReport {
        val scan = corpus.scan(globs, extraPrunedPathParts)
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
