package dev.lattenero.brain.rag

import dev.lattenero.brain.chat.ChatProvider
import dev.lattenero.brain.chat.ChatResult
import dev.lattenero.brain.embeddings.EmbeddingProvider
import kap.Kap
import kap.bestEffort
import kap.evalGraph
import kap.map
import kap.recover
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * `rerank` is the product default: the second stage named by the policy's
 * [RerankStage] rides. LISTWISE asks [Rerank] to order the policy's bounded
 * candidate window; the optional learned ranker selects the winner, while the
 * original k hits keep every other slot. CROSS lets the local [CrossEncoder]
 * rank a wider window and select k;
 * CROSS_THEN_LISTWISE lets the encoder choose the five and the listwise model
 * order them. A stage that fails mid-run degrades to the order it received,
 * and `reranked=false` says so.
 *
 * The default product path is document-first: candidates are grouped by
 * document, scored by hierarchical RRF (best rank per leg), and selected one
 * chunk per document before any second chunk is allowed. See
 * [DocumentFusion] and [DocumentSelection].
 *
 * `iterate` asks for the agentic loop ([MultiHop]): the question is decomposed
 * into independent sub-queries, each one retrieved, and every leg fuses with
 * the same RRF — for questions that span two concerns, which single-pass
 * retrieval ranks by the dominant vocabulary alone. Opt-in like a chat-call
 * enhancement: a decomposition spends a chat call per query, so the caller decides.
 */
@Serializable
data class QueryRequest(
    val query: String,
    val k: Int = RagStore.DEFAULT_K,
    /** Product default: order the bounded listwise window when a chat model is wired. False opts out. */
    val rerank: Boolean? = null,
    val iterate: Boolean = false,
    /** Adds one HyDE leg: a hypothetical answer passage embedded as a document. */
    val hyde: Boolean = false,
    /**
     * Candidate-only lexical relaxation: an OR-lexeme leg fused with the
     * strict hybrid list. Production queries leave it off; the eval's depth-50
     * candidate pass uses it to distinguish true absence from a strict-FTS
     * miss caused by one absent word.
     */
    val relaxed: Boolean = false,
)

@Serializable
data class IndexRequest(val globs: List<String> = emptyList())

@Serializable
data class Citation(val uri: String, val title: String, val heading: String, val ordinal: Int, val score: Double)

/**
 * `reranked` says whether the second stage actually rode: a request that
 * asked for it but degraded (chat failure, unparsable verdict) answers with
 * the fused order AND `reranked = false` — the flag is the honest stage.
 *
 * `topSimilarity`/`relevant` are the confidence floor: RRF scores are
 * rank-based and saturate (~0.03 for hits and noise alike, measured 22/11),
 * so the best returned hit's VECTOR similarity is the only signal that
 * separates "the corpus is about this" from garbage served with an answer's
 * face. It is the maximum over the selected hits, not the first chunk, because
 * document selection chooses the evidence carrier.
 *
 * `searched` is the English text the store was searched with: the query as
 * asked, or its restatement when the question came in another language (the
 * English-input law of 26/11). The log records this one, never the foreign
 * text — the database, like the store, is English.
 */
@Serializable
data class QueryResponse(
    val query: String,
    val embedModel: String,
    val hits: List<Hit>,
    val citations: List<Citation>,
    val reranked: Boolean = false,
    val topSimilarity: Double? = null,
    val relevant: Boolean = true,
    val searched: String? = null,
)

class RagQueryException(message: String) : IllegalArgumentException(message)

/**
 * The served evidence is close enough to answer: the best vector similarity
 * clears [RagService.CONFIDENCE_FLOOR]. A text-only answer (no similarity at
 * all) cannot clear a cosine floor and is not "relevant" by this law — the
 * answer lane refuses it; retrieval still serves it for callers that want the
 * hits.
 */
internal fun isRelevant(topSimilarity: Double?): Boolean =
    topSimilarity != null && topSimilarity >= RagService.CONFIDENCE_FLOOR

/**
 * The final public selection: at most [maxPerDocument] chunks from one URI,
 * then the deferred chunks fill any remaining slots. A reranker tends to put
 * every chunk of the file it likes first (measured: four CircuitBreaker.kt
 * chunks in one top five), which hides a second valid answer; diversity is a
 * selection law, not a rerank instruction the model can ignore.
 */
internal fun selectDiverse(hits: List<Hit>, k: Int, maxPerDocument: Int = 2): List<Hit> {
    val selected = ArrayList<Hit>(k)
    val deferred = ArrayList<Hit>()
    val counts = HashMap<String, Int>()
    for (hit in hits) {
        val seen = counts[hit.uri] ?: 0
        if (seen < maxPerDocument) {
            counts[hit.uri] = seen + 1
            selected += hit
        } else {
            deferred += hit
        }
    }
    return (selected + deferred).take(k)
}

/** The optional second-stage instruments, injected together because they share one policy. */
data class RerankInstruments(
    val crossEncoder: CrossEncoder? = null,
    val ranker: RankerModel? = null,
)

/** Retrieval only: the caller (harness, bot, eval) composes the answer from cited chunks. */
// The constructor IS the dependency surface (provider, store, chat, deadline, policy,
// instruments); a config object would only hide the wiring the composition root owns.
@Suppress("LongParameterList")
class RagService(
    private val provider: EmbeddingProvider,
    private val store: RagStore,
    private val chat: ChatProvider? = null,
    private val documentTexts: DocumentTextReader? = null,
    private val policy: RetrievalPolicy = RetrievalPolicy(),
    instruments: RerankInstruments = RerankInstruments(),
    /** The read path's chat deadline; READ_CHAT_DEADLINE is the product value, tests shorten it. */
    private val readChatDeadline: Duration = READ_CHAT_DEADLINE,
) {
    private val log = LoggerFactory.getLogger("agent-brain.rag")

    /** The second-stage dispatch as one value: which mechanism rides, and the honest flag. */
    private val dispatch = RerankDispatch(
        chat,
        instruments.crossEncoder,
        policy.rerankStage,
        instruments.ranker,
        log,
    )

    /**
     * One optional chat call under the read deadline: null when the call fails
     * or exceeds [readChatDeadline]. Every read-path enhancement (restatement,
     * decomposition, HyDE, rerank) rides this shape, so a slow chat relay
     * degrades the stage instead of holding the query.
     */
    private suspend fun chatAnswer(stage: String, call: suspend () -> ChatResult): ChatResult? =
        Kap { withTimeoutOrNull(readChatDeadline) { call() } }
            .map { result ->
                if (result == null) {
                    log.warn(CHAT_TIMEOUT_LINE, stage, readChatDeadline)
                    null
                } else {
                    result
                }
            }
            .recover { error ->
                log.warn(CHAT_FAILED_LINE, stage, error.message)
                null
            }
            .evalGraph()

    /** The public shape: callers that only serve a query do not pay for a trace they never read. */
    suspend fun query(request: QueryRequest): QueryResponse = execute(request).response

    /**
     * The same retrieval with its stage trace. One pipeline, two views: the
     * response is what the boundary serves, the trace is what eval uses to
     * distinguish candidate absence from fusion or rerank loss.
     */
    suspend fun execute(request: QueryRequest): QueryExecution {
        val text = request.query.trim()
        if (text.isEmpty()) throw RagQueryException("query must not be empty")
        if (request.k !in 1..MAX_K) throw RagQueryException("k must be between 1 and $MAX_K")
        val queryLegs = QueryExpansion.legs(text, restate(text))
        // The reranker sees the document-level pool; a document is ranked once,
        // never once per chunk. The public k cuts after that ranking. The legs
        // may propose deeper than the public k, and the cross stage widens the
        // selection window once more: the policy owns both depths.
        val retrievalK = policy.retrievalDepth(request.k)
        val relaxed = request.relaxed || policy.relaxedByDefault
        val fused = if (request.iterate) {
            searchIterated(queryLegs, text, retrievalK, request.hyde, relaxed)
        } else {
            searchFused(queryLegs, retrievalK, request.hyde, relaxed)
        }
        val terms = relaxedTerms(QueryExpansion.coverageText(text))
        val exactTerms = ExactQueryTerms.of(text)
        val coverage = DocumentCoverage.of(
            documentTexts,
            fused.documents.take(COVERAGE_DOCS),
            terms,
        ) { reason ->
            log.warn("document coverage: the read failed ({}); ranking falls back to the leg votes", reason)
        }
        val selected = DocumentSelection.select(
            fused.documents,
            policy.selectionDepth(request.k),
            terms,
            coverage,
            exactTerms,
        )
        val outcome = dispatch.apply(request, text, selected) { q, candidateHits ->
            rerank(q, candidateHits)
        }
        val hits = outcome.hits
        val topSim = hits.mapNotNull { it.similarity }.maxOrNull()
        val response = QueryResponse(
            query = text,
            embedModel = provider.model,
            hits = hits,
            citations = hits.map { Citation(it.uri, it.title, it.heading, it.ordinal, it.score) },
            reranked = outcome.reranked,
            topSimilarity = topSim,
            relevant = isRelevant(topSim),
            searched = queryLegs.primary,
        )
        val trace = RetrievalTrace(
            legs = fused.legs,
            fused = TracedHit.of(fused.hits),
            rerankRequested = outcome.requested,
            reranked = outcome.reranked,
            final = TracedHit.of(hits),
        )
        return QueryExecution(response, trace)
    }

    suspend fun stats(): RagStats = store.stats()

    private data class FusedStage(
        val hits: List<Hit>,
        val legs: List<LegTrace>,
        val documents: List<DocumentCandidate>,
        val found: List<LegHits>,
    )

    /** One query text proposes both detailed chunks and document-level representatives. */
    private suspend fun retrieve(
        role: QueryExpansion.LegRole,
        text: String,
        k: Int,
        relaxed: Boolean,
    ): List<LegHits> {
        val embedding = provider.embed(listOf(RagEmbeddingText.query(provider.model, text))).single()
        val candidates = store.searchCandidates(embedding, text, provider.model, k, relaxed)
        return listOf(
            LegHits(role, text, candidates.chunks),
            LegHits(QueryExpansion.LegRole.DOCUMENT, text, candidates.documents),
        )
    }

    private fun fuse(found: List<LegHits>, k: Int): FusedStage {
        val byId = found.flatMap { it.hits }.distinctBy { it.chunkId }.associateBy { it.chunkId }
        val ranked = Rrf.fuse(found.map { leg -> leg.hits.map { it.chunkId.value } })
        val chunkScores = ranked.associate { ChunkId(it.id) to it.score }
        val fused = ranked
            .mapNotNull { entry -> byId[ChunkId(entry.id)]?.copy(score = entry.score) }
            .take(k)
        return FusedStage(
            hits = fused,
            legs = found.map { LegTrace(it.role, it.text, TracedHit.of(it.hits)) },
            documents = DocumentFusion.rank(found, chunkScores),
            found = found,
        )
    }

    /**
     * Every expansion adds chunk and document candidates; no new leg replaces
     * an existing one. HyDE adds one hypothetical-answer document leg: its
     * embedding uses the document prefix while full-text keeps the query.
     */
    private suspend fun searchFused(
        legs: QueryExpansion.Legs,
        k: Int,
        hyde: Boolean,
        relaxed: Boolean,
    ): FusedStage {
        val base = retrieveBaseLegs(legs, policy.legConcurrency) { role, text ->
            retrieve(role, text, k, relaxed)
        }
        val hypothetical = if (!hyde) {
            null
        } else {
            val author = chat
            val passage = if (author == null) {
                null
            } else {
                val answer = chatAnswer(STAGE_HYDE) {
                    author.completeJson(HyDe.systemPrompt(), HyDe.userPrompt(legs.primary), HyDe.SCHEMA)
                }
                answer?.let { HyDe.parse(it.text, it.truncated) }
            }
            passage?.let { text ->
                val embedding = provider.embed(listOf(RagEmbeddingText.document(provider.model, text))).single()
                LegHits(
                    QueryExpansion.LegRole.HYPOTHETICAL,
                    text,
                    store.search(embedding, legs.primary, provider.model, k),
                )
            }
        }
        return fuse(base + listOfNotNull(hypothetical), k)
    }

    /** The English restatement, or null when there is nothing to add. Never throws. */
    private suspend fun restate(text: String): String? {
        val chat = this.chat ?: return null
        val answer = chatAnswer(STAGE_EXPANSION) {
            chat.completeJson(
                QueryExpansion.systemPrompt(),
                QueryExpansion.userPrompt(text),
                QueryExpansion.SCHEMA,
            )
        }
        return answer?.let { QueryExpansion.parse(it.text, text) }
    }

    /**
     * The agentic loop, COMPOSED with the bilingual stage: the fused order
     * (original + English restatement) is the first leg, and each sub-query
     * the decomposer produced adds one more leg — all fused by [Rrf]. No chat,
     * a failed decomposition, or a failed leg degrades to fewer legs —
     * retrieval never breaks because the loop could not ask (the rerank's
     * law, restated for the loop).
     */
    private suspend fun searchIterated(
        legs: QueryExpansion.Legs,
        text: String,
        k: Int,
        hyde: Boolean,
        relaxed: Boolean,
    ): FusedStage {
        val base = searchFused(legs, k, hyde, relaxed)
        val subQueries = decompose(text)
        val subLegs = subQueries.flatMap { sub ->
            Kap { retrieve(QueryExpansion.LegRole.SUB_QUERY, sub, k, relaxed) }
                .recover { error ->
                    log.warn(SUB_QUERY_FAILED_LINE, error.message)
                    emptyList()
                }
                .evalGraph()
        }
        return fuse(base.found + subLegs, k)
    }

    /** The independent sub-queries, or an empty list when there is nothing to add. Never throws. */
    private suspend fun decompose(text: String): List<String> {
        val chat = this.chat ?: return emptyList()
        val answer = chatAnswer(STAGE_MULTIHOP) {
            chat.completeJson(MultiHop.systemPrompt(), MultiHop.userPrompt(text), MultiHop.SCHEMA)
        }
        return answer?.let { MultiHop.parse(it.text, text) }.orEmpty()
    }

    /**
     * The listwise second stage. No chat wired = a config error, thrown loudly —
     * a caller asking for a stage that cannot exist is a mistake, not weather.
     * A chat failure or an unparsable verdict mid-run degrades to the fused
     * order with `reranked = false` (the rerank is best-effort BY DESIGN: a
     * broken reranker must never break retrieval).
     *
     * Measured on production-recall 02/12: target 17->20, multi-URI answer
     * 31->26, p95 5.1s->9.4s. The target gain does not repay the answer loss,
     * so this stage stays opt-in and the product path leaves it off.
     */
    private suspend fun rerank(query: String, fused: List<Hit>): Pair<List<Hit>, Boolean> {
        val chat = this.chat ?: throw RagQueryException(RERANK_NO_CHAT)
        val answer = chatAnswer(STAGE_RERANK) {
            chat.completeJson(
                Rerank.systemPrompt(fused.size),
                Rerank.userPrompt(query, fused),
                Rerank.SCHEMA,
                maxTokens = Rerank.MAX_TOKENS,
            )
        }
        val verdict = answer?.let { result ->
            Rerank.parseVerdict(result.text).also { parsed ->
                if (parsed == null) {
                    log.warn(RERANK_UNPARSABLE_LINE, result.text.length, result.text.take(2000))
                }
            }
        }
        return Rerank.apply(verdict, fused) to (verdict != null)
    }

    companion object {
        const val MAX_K = 50
        /** Full-document coverage is fetched only for the leading candidates. */
        const val COVERAGE_DOCS = 20

        /**
         * The confidence floor. First measured 22/11 with nomic-embed-text
         * (relevant 0.5686–0.7904, noise 0.4341–0.5667 → 0.55). Recalibrated
         * 2026-12-09 on 68 REAL queries with qwen3-embedding-8b: judge-marked
         * no-relevant rows (51) max top similarity 0.20–0.86, mean 0.34;
         * judge-marked relevant rows (17) 0.51–0.86, mean 0.74. At 0.50 the
         * floor flags 49/51 of the no-relevant rows and 0/17 of the relevant
         * ones (0.55 would flag one real query at 0.513). The two unflagged
         * rows score 0.86 and 0.74 — both in-domain questions the judge
         * itself misgraded. `relevant` is what the answer lane reads before
         * spending a model call (AnswerService).
         */
        const val CONFIDENCE_FLOOR = 0.50

        /**
         * The read path's chat deadline. Every optional chat stage in a query
         * (restatement, decomposition, HyDE, rerank) is best-effort by design,
         * so a provider slower than this degrades that stage inside the read
         * budget instead of holding the query for the chat client's 240 s
         * ceiling (measured 15/12: the production POST hung past 30 s while
         * the chat relay was slow).
         */
        val READ_CHAT_DEADLINE: Duration = 8.seconds

        /** The read path's stage names, error and log lines: one named value each. */
        private const val STAGE_EXPANSION = "query expansion"
        private const val STAGE_MULTIHOP = "multi-hop"
        private const val STAGE_HYDE = "hyde"
        private const val STAGE_RERANK = "rerank"
        private const val RERANK_NO_CHAT = "rerank requested but no chat model is wired"
        private const val CHAT_FAILED_LINE = "{}: chat call failed ({}): the stage degrades"
        private const val CHAT_TIMEOUT_LINE = "{}: chat call exceeded {}: the stage degrades"
        private const val RERANK_UNPARSABLE_LINE = "rerank: unparsable verdict ({} chars): {}"
        private const val SUB_QUERY_FAILED_LINE = "multi-hop: the sub-query leg failed ({}) — the other legs stand"
    }
}

private const val CROSS_RERANK_FAILED_LINE = "cross rerank: the model call failed ({}) — the selection order stands"

/** The second stage's result: the served hits, whether it was asked for, and whether it rode. */
private data class RerankOutcome(val hits: List<Hit>, val requested: Boolean, val reranked: Boolean)

private class RerankDispatch(
    private val chat: ChatProvider?,
    private val crossEncoder: CrossEncoder?,
    private val stage: RerankStage,
    private val ranker: RankerModel?,
    private val log: Logger,
) {
    suspend fun apply(
        request: QueryRequest,
        query: String,
        selected: List<Hit>,
        listwise: suspend (String, List<Hit>) -> Pair<List<Hit>, Boolean>,
    ): RerankOutcome {
        val crossStage = stage != RerankStage.LISTWISE
        val requested = request.rerank ?: (chat != null || (crossStage && crossEncoder != null))
        return if (!requested) {
            RerankOutcome(selected.take(request.k), requested = false, reranked = false)
        } else if (!crossStage) {
            val (ordered, applied) = listwise(query, selected)
            val winner = ranker?.let { ListwiseRanker.choose(it, query, ordered, selected) } ?: ordered.firstOrNull()
            val hits = Rerank.promoteWinner(listOfNotNull(winner), selected.take(request.k), request.k)
            RerankOutcome(hits, requested = true, reranked = applied)
        } else {
            val (ordered, applied) = crossRerank(query, selected, request.k, if (chat == null) null else listwise)
            RerankOutcome(ordered, requested = true, reranked = applied)
        }
    }

    /**
     * The cross-encoder stage: score the whole window, order by score, select k
     * with the product's diversity law. An inference failure degrades to the
     * selection order with `reranked = false`; a cross stage without an encoder
     * is a config error, thrown here. The hybrid hands the encoder's five to
     * [listwise]; a chat failure leaves the encoder's order and `reranked = true`
     * still tells the truth — the second stage did ride.
     */
    private suspend fun crossRerank(
        query: String,
        candidates: List<Hit>,
        k: Int,
        listwise: (suspend (String, List<Hit>) -> Pair<List<Hit>, Boolean>)?,
    ): Pair<List<Hit>, Boolean> {
        val wired = crossEncoder
            ?: throw RagQueryException("cross rerank requested but no cross-encoder is wired")
        val scores: List<Double>? = Kap { wired.score(query, candidates.map { it.content }) }
            .bestEffort { error -> log.warn(CROSS_RERANK_FAILED_LINE, error.message) }
            .evalGraph()
        if (scores == null) return candidates.take(k) to false
        val ordered = CrossEncoderRerank.select(candidates, scores, k)
        return if (stage == RerankStage.CROSS_THEN_LISTWISE && listwise != null) {
            listwise(query, ordered).first to true
        } else {
            ordered to true
        }
    }
}
