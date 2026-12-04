package dev.lattenero.brain.rag

import dev.lattenero.brain.chat.ChatException
import dev.lattenero.brain.chat.ChatProvider
import dev.lattenero.brain.embeddings.EmbeddingProvider
import dev.lattenero.brain.embeddings.ProviderException
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.sql.SQLException

/**
 * `rerank` asks for the listwise second stage ([Rerank]) over a pool of
 * document representatives. The fused document order stands when no chat is
 * wired (a config error — ask loudly) while a chat failure mid-run degrades
 * honestly to it. The bot's memory-injection path never asks (a rerank spends
 * a chat call per query); the eval and the tools that can afford it do. The
 * measured chunk-level A/B lost multi-URI answers, so this stays opt-in.
 *
 * The default product path is document-first: candidates are grouped by
 * document, scored by hierarchical RRF (best rank per leg), and selected one
 * chunk per document before any second chunk is allowed. See
 * [DocumentFusion] and [DocumentSelection].
 *
 * `iterate` asks for the agentic loop ([MultiHop]): the question is decomposed
 * into independent sub-queries, each one retrieved, and every leg fuses with
 * the same RRF — for questions that span two concerns, which single-pass
 * retrieval ranks by the dominant vocabulary alone. Opt-in like `rerank`: a
 * decomposition spends a chat call per query, so the caller decides.
 */
@Serializable
data class QueryRequest(
    val query: String,
    val k: Int = RagStore.DEFAULT_K,
    val rerank: Boolean = false,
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

/** Retrieval only: the caller (harness, bot, eval) composes the answer from cited chunks. */
class RagService(
    private val provider: EmbeddingProvider,
    private val store: RagStore,
    private val chat: ChatProvider? = null,
    private val documentTexts: DocumentTextReader? = null,
    /** Production default: the OR-lexeme leg on every query (measured +5 canonical target). */
    private val relaxedByDefault: Boolean = false,
    /** Chunks each leg may propose before selection; 0 ties it to k (the old behavior). */
    private val legDepth: Int = 0,
) {
    private val log = LoggerFactory.getLogger(RagService::class.java)

    /**
     * One degradation shape for every OPTIONAL chat stage (expansion,
     * decomposition, rerank): the block runs, a [ChatException] logs through
     * the logger and collapses to null — the stage's leg simply does not
     * exist, retrieval never breaks because an enhancement could not ask
     * (the rerank law, stated once instead of three times).
     */
    private suspend fun <T> bestEffort(stage: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: ChatException) {
        log.warn("{}: the chat call failed ({}) — the stage degrades, the original query stands", stage, e.message)
        null
    }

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
        // never once per chunk. The public k cuts after that ranking.
        // The legs may propose deeper than the public k: the near misses live at
        // chunk rank 6-20, and selection still cuts at k (measured atlas).
        val retrievalK = maxOf(request.k, if (request.rerank) RERANK_DEPTH else 0, legDepth)
        val relaxed = request.relaxed || relaxedByDefault
        val fused = if (request.iterate) {
            searchIterated(queryLegs, text, retrievalK, request.hyde, relaxed)
        } else {
            searchFused(queryLegs, retrievalK, request.hyde, relaxed)
        }
        val terms = relaxedTerms(QueryExpansion.coverageText(text))
        val coverage = DocumentCoverage.of(
            documentTexts,
            fused.documents.take(COVERAGE_DOCS),
            terms,
        ) { reason ->
            log.warn("document coverage: the read failed ({}); ranking falls back to the leg votes", reason)
        }
        val selected = DocumentSelection.select(fused.documents, request.k, terms, coverage)
        val (hits, reranked) = if (request.rerank) {
            val pool = DocumentSelection.select(fused.documents, retrievalK, terms, coverage)
            val (ordered, applied) = rerank(text, pool)
            ordered.take(request.k) to applied
        } else {
            selected to false
        }
        val topSim = hits.mapNotNull { it.similarity }.maxOrNull()
        val response = QueryResponse(
            query = text,
            embedModel = provider.model,
            hits = hits,
            citations = hits.map { Citation(it.uri, it.title, it.heading, it.ordinal, it.score) },
            reranked = reranked,
            topSimilarity = topSim,
            relevant = topSim != null && topSim >= CONFIDENCE_FLOOR,
            searched = queryLegs.primary,
        )
        val trace = RetrievalTrace(
            legs = fused.legs,
            fused = TracedHit.of(fused.hits),
            rerankRequested = request.rerank,
            reranked = reranked,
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
        val base = (listOf(legs.primary) + legs.extras)
            .mapIndexed { index, text -> retrieve(legs.roleAt(index), text, k, relaxed) }
            .flatten()
        val hypothetical = if (!hyde) {
            null
        } else {
            val author = chat
            val passage = if (author == null) {
                null
            } else {
                bestEffort("hyde") {
                    val answer = author.completeJson(HyDe.systemPrompt(), HyDe.userPrompt(legs.primary), HyDe.SCHEMA)
                    HyDe.parse(answer.text, answer.truncated)
                }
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
        return bestEffort("query expansion") {
            QueryExpansion.parse(
                chat.completeJson(
                    QueryExpansion.systemPrompt(),
                    QueryExpansion.userPrompt(text),
                    QueryExpansion.SCHEMA,
                ).text,
                text,
            )
        }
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
            try {
                retrieve(QueryExpansion.LegRole.SUB_QUERY, sub, k, relaxed)
            } catch (e: ProviderException) {
                log.warn("multi-hop: the sub-query leg failed ({}) — the other legs stand", e.message)
                emptyList()
            } catch (e: SQLException) {
                log.warn("multi-hop: the sub-query leg failed ({}) — the other legs stand", e.message)
                emptyList()
            }
        }
        return fuse(base.found + subLegs, k)
    }

    /** The independent sub-queries, or an empty list when there is nothing to add. Never throws. */
    private suspend fun decompose(text: String): List<String> {
        val chat = this.chat ?: return emptyList()
        val result = bestEffort("multi-hop") {
            chat.completeJson(MultiHop.systemPrompt(), MultiHop.userPrompt(text), MultiHop.SCHEMA)
        }
        return result?.let { MultiHop.parse(it.text, text) }.orEmpty()
    }

    /**
     * The second stage. No chat wired = a config error, thrown loudly — a
     * caller asking for a stage that cannot exist is a mistake, not weather.
     * A chat failure or an unparsable verdict mid-run degrades to the fused
     * order with `reranked = false` (the rerank is best-effort BY DESIGN: a
     * broken reranker must never break retrieval).
     *
     * Measured on production-recall 02/12: target 17->20, multi-URI answer
     * 31->26, p95 5.1s->9.4s. The target gain does not repay the answer loss,
     * so this stage stays opt-in and the product path leaves it off.
     */
    private suspend fun rerank(query: String, fused: List<Hit>): Pair<List<Hit>, Boolean> {
        val chat = this.chat ?: throw RagQueryException("rerank requested but no chat model is wired")
        val verdict = bestEffort("rerank") {
            val raw = chat.completeJson(
                Rerank.systemPrompt(fused.size),
                Rerank.userPrompt(query, fused),
                Rerank.SCHEMA,
                maxTokens = Rerank.MAX_TOKENS,
            ).text
            Rerank.parseVerdict(raw).also { parsed ->
                if (parsed == null) log.warn("rerank: unparsable verdict ({} chars): {}", raw.length, raw.take(2000))
            }
        }
        return Rerank.apply(verdict, fused) to (verdict != null)
    }

    companion object {
        const val MAX_K = 50
        const val RERANK_DEPTH = 30
        /** Full-document coverage is fetched only for the leading candidates. */
        const val COVERAGE_DOCS = 20

        /**
         * The confidence floor, measured 22/11 on the live corpus with
         * nomic-embed-text: known-relevant queries' top-1 cosine similarity
         * spanned 0.5686–0.7904, noise queries 0.4341–0.5667. 0.55 cuts the
         * clear garbage (≤ 0.50) with margin and keeps every relevant probe
         * with margin — the boundary band passes by design: a false
         * "nothing relevant" on a real query costs more than a borderline
         * hit served on noise (the safe error direction).
         */
        const val CONFIDENCE_FLOOR = 0.55
    }
}
