package dev.lattenero.brain.rag

import com.pgvector.PGvector
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.db.inTransaction
import dev.lattenero.brain.db.toVectorText
import kap.KapTypeSafe
import kap.evalGraph
import kotlinx.serialization.Serializable

@Serializable
data class Hit(
    val chunkId: ChunkId,
    val docId: DocId,
    val uri: String,
    val title: String,
    val heading: String,
    val ordinal: Int,
    val content: String,
    val score: FusedScore,
    val vectorRank: Int?,
    val textRank: Int?,
    /** The vector cosine similarity — the relevance signal RRF cannot express; null on FTS-only hits. */
    val similarity: Similarity? = null,
)

@Serializable
@KapTypeSafe
data class RagStats(val documents: Long, val chunks: Long, val bySource: Map<String, Long>)

/**
 * Full document texts for evidence grading: a citation points at a document,
 * not one chunk, so document-level facts (needles split across chunks) are
 * checked against this reader rather than the selected snippet.
 */
interface DocumentTextReader {
    suspend fun contents(ids: Collection<Long>): Map<Long, String>
}

class RagDocumentReader(private val db: Database) : DocumentTextReader {
    override suspend fun contents(ids: Collection<Long>): Map<Long, String> {
        if (ids.isEmpty()) return emptyMap()
        return db.withDriver { brainDb ->
            brainDb.ragQueries.documentContentsByIds(ids.toTypedArray())
                .executeAsList()
                .associate { it.id to it.content }
        }
    }
}

/** A bounded OR query: enough recall without letting a long question become a term dump. */
private const val MAX_RELAXED_TERMS = 32
private const val MIN_RELAXED_TERM_LENGTH = 3
private val RELAXED_TERM_SEPARATOR = Regex("[^a-z0-9]+")

/**
 * Function words carry no retrieval signal and, under OR semantics, drown a
 * code constant in prose matches. Kept deliberately small and English: the
 * corpus is English by law, and the list only has to remove the grammar that
 * makes a coverage rank noisy.
 */
private val ENGLISH_STOPWORDS = setOf(
    "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "for", "from",
    "has", "have", "how", "i", "if", "in", "is", "it", "its", "of", "on", "or", "s",
    "that", "the", "their", "then", "there", "these", "this", "to", "was", "were", "what",
    "when", "where", "which", "who", "why", "will", "with", "would",
)

/**
 * The relaxed lexical terms as values: lowercase alphanumeric words, grammar
 * removed, duplicates collapsed, bounded. Coverage-first ranking then prefers
 * the chunk that matches the most content terms, so one absent word cannot
 * hide a document that owns the rest.
 */
internal fun relaxedTerms(text: String): List<String> = text.lowercase()
    .split(RELAXED_TERM_SEPARATOR)
    .filter { it.length >= MIN_RELAXED_TERM_LENGTH && it !in ENGLISH_STOPWORDS }
    .distinct()
    .take(MAX_RELAXED_TERMS)

/** The terms as the PostgreSQL OR query the relaxed SQL leg consumes. */
internal fun relaxedTsQuery(text: String): String = relaxedTerms(text).joinToString(" | ")

/** How many distinct query terms a chunk's own token set carries; the coverage rank of the relaxed leg. */
internal fun lexicalCoverage(content: String, terms: List<String>): Int {
    val tokens = content.lowercase().split(RELAXED_TERM_SEPARATOR).toSet()
    return terms.count { it in tokens }
}

/**
 * documents + chunks in Postgres. Hybrid retrieval fuses two ranked lists
 * with Reciprocal Rank Fusion (k = [RRF_K]): cosine over pgvector and
 * full-text over the generated tsvector. Both legs filter by the current
 * embedding model so a mixed table (ADR-004) can never rank apples against
 * oranges. Every hit carries its citation: uri, title, heading, ordinal.
 */
@Suppress("TooManyFunctions") // one IO function per store query; the surface is the schema
class RagStore(private val db: Database) {
    data class ChunkRow(
        val ordinal: Int,
        val heading: String,
        val content: String,
        val embedding: FloatArray,
        val context: String? = null,
    )
    data class DocumentCardRow(val text: String, val embedding: FloatArray)

    @KapTypeSafe
    data class SearchCandidates(val chunks: List<Hit>, val documents: List<Hit>)

    sealed interface Upsert {
        fun <R> fold(unchanged: (Unchanged) -> R, changed: (Changed) -> R): R

        data class Unchanged(val docId: Long) : Upsert {
            override fun <R> fold(unchanged: (Unchanged) -> R, changed: (Changed) -> R): R = unchanged(this)
        }

        data class Changed(val docId: Long, val inserted: Boolean) : Upsert {
            override fun <R> fold(unchanged: (Unchanged) -> R, changed: (Changed) -> R): R = changed(this)
        }
    }

    /** Inserts or updates by uri; unchanged content (same sha) is left alone and reported as such. */
    suspend fun upsertDocument(source: String, uri: String, title: String, content: String, sha: String): Upsert = db.withDriver { brainDb ->
        val existing = brainDb.ragQueries.existingDoc(uri).executeAsOneOrNull()
        if (existing != null && existing.content_sha == sha) return@withDriver Upsert.Unchanged(existing.id)
        val id = brainDb.ragQueries.upsertDocument(source, uri, title, content, sha).executeAsOne()
        Upsert.Changed(id, inserted = existing == null)
    }

    /**
     * One completed index run, recorded for the health layer. The question the
     * health check answers is "when did the index last run?", never "when did
     * content last change?" — a quiet corpus is not a stale index.
     */
    suspend fun recordIndexRun(report: IndexReport): Unit = db.withConnection { conn ->
        conn.prepareStatement(
            "INSERT INTO index_runs (documents, indexed, unchanged, failed, duration_ms) " +
                "VALUES (?, ?, ?, ?, ?)",
        ).use { statement ->
            listOf<Any>(report.documents, report.indexed, report.unchanged, report.failed.size, report.durationMs)
                .forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeUpdate()
        }
    }

    /** Replaces a document's chunks, card and contextual retrieval fields in one transaction. */
    @Suppress("LongParameterList") // the three optional projections: card, context and questions
    suspend fun replaceChunks(
        docId: Long,
        embedModel: String,
        rows: List<ChunkRow>,
        card: DocumentCardRow? = null,
        context: DocumentContext? = null,
        questions: DocumentQuestions? = null,
    ): Int = db.withDriver { brainDb ->
        brainDb.transaction {
            brainDb.ragQueries.deleteChunksByDoc(docId)
            for (row in rows) {
                brainDb.ragQueries.insertChunk(
                    docId,
                    row.ordinal,
                    row.heading,
                    row.content,
                    row.context,
                    embedModel,
                    row.embedding.toVectorText(),
                )
            }
            if (card != null) {
                brainDb.ragQueries.updateDocumentCard(
                    docId = docId,
                    cardText = card.text,
                    embedModel = embedModel,
                    embedding = card.embedding.toVectorText(),
                )
            }
            if (context != null) {
                brainDb.ragQueries.updateDocumentContext(
                    docId = docId,
                    contextText = context.text,
                    contextModel = context.model,
                    contextOrigin = context.origin.wire,
                )
            }
            if (questions != null) {
                brainDb.ragQueries.updateDocumentQuestions(
                    docId = docId,
                    text = questions.text,
                    model = questions.model,
                )
            }
        }
        rows.size
    }

    suspend fun deleteDocumentsNotIn(source: String, keptUris: Collection<String>): Int =
        db.withDriver { brainDb ->
            brainDb.ragQueries.deleteDocumentsNotIn(source, keptUris.toTypedArray()).value.toInt()
        }

    /** Deletes one document; its chunks cascade via the foreign key. For documents that chunk to nothing. */
    suspend fun deleteDocument(docId: Long) {
        db.withDriver { brainDb -> brainDb.ragQueries.deleteDocument(docId).executeAsOne() }
    }

    suspend fun search(queryEmbedding: FloatArray, queryText: String, embedModel: String, k: Int = DEFAULT_K): List<Hit> = db.withDriver { brainDb ->
        val candidates = maxOf(k * CANDIDATE_FACTOR, MIN_CANDIDATES)
        brainDb.ragQueries.searchRag(
            queryEmbedding.toVectorText(),
            embedModel,
            candidates,
            queryText,
            k.toLong(),
        ).executeAsList().map {
            Hit(
                chunkId = ChunkId(it.id),
                docId = DocId(it.doc_id),
                uri = it.uri,
                title = it.title,
                heading = it.heading,
                ordinal = it.ordinal,
                content = it.content,
                score = it.score?.toDouble() ?: 0.0,
                vectorRank = it.vec_rank?.toInt(),
                textRank = it.fts_rank?.toInt(),
                similarity = it.sim,
            )
        }
    }

    /**
     * Candidate-only lexical recall: OR semantics over the query's lexemes.
     * The strict leg is an AND and returns nothing when one word is absent;
     * this leg ranks the chunks that match any term, and [searchCandidates]
     * fuses it with the strict list under RRF.
     */
    suspend fun searchRelaxed(queryText: String, embedModel: String, k: Int = DEFAULT_K): List<Hit> {
        val terms = relaxedTerms(queryText)
        if (terms.isEmpty()) return emptyList()
        return db.withDriver { brainDb ->
            val candidates = maxOf(k * RELAXED_CANDIDATE_FACTOR, MIN_RELAXED_CANDIDATES)
            brainDb.ragQueries.searchRagRelaxed(
                model = embedModel,
                n = candidates,
                terms = terms.joinToString(" "),
            ).executeAsList().map {
                Hit(
                    chunkId = ChunkId(it.id),
                    docId = DocId(it.doc_id),
                    uri = it.uri,
                    title = it.title,
                    heading = it.heading,
                    ordinal = it.ordinal,
                    content = it.content,
                    score = 0.0,
                    vectorRank = null,
                    textRank = it.r.toInt(),
                    similarity = null,
                )
            }
        }
    }

    /** Chunk hybrid search and one document representative share one embedding. */
    suspend fun searchCandidates(
        queryEmbedding: FloatArray,
        queryText: String,
        embedModel: String,
        k: Int = DEFAULT_K,
        relaxed: Boolean = false,
    ): SearchCandidates = kap(::SearchCandidates)
        .with { chunks from chunkCandidates(queryEmbedding, queryText, embedModel, k, relaxed) }
        .with { documents from searchDocumentCards(queryEmbedding, embedModel, DOCUMENT_LEG_DEPTH) }
        .evalGraph()

    /**
     * The chunk candidate pool: the strict hybrid order, plus — only when the
     * caller asks for candidate depth — the OR-lexeme leg fused under the same
     * RRF. The strict list keeps its ranks; the relaxed leg can only add or
     * reorder candidates, never remove one from the pool.
     */
    private suspend fun chunkCandidates(
        queryEmbedding: FloatArray,
        queryText: String,
        embedModel: String,
        k: Int,
        relaxed: Boolean,
    ): List<Hit> {
        val strict = search(queryEmbedding, queryText, embedModel, k)
        if (!relaxed) return strict
        val terms = relaxedTerms(queryText)
        val extra = searchRelaxed(queryText, embedModel, k)
            .map { hit -> hit to lexicalCoverage(hit.content, terms) }
            .sortedWith(
                compareByDescending<Pair<Hit, Int>> { it.second }
                    .thenBy { it.first.textRank ?: Int.MAX_VALUE }
                    .thenBy { it.first.chunkId },
            )
            .map { it.first }
        val candidates = if (extra.isEmpty()) {
            strict
        } else {
            val byId = (strict + extra).distinctBy { it.chunkId }.associateBy { it.chunkId }
            Rrf.fuse(listOf(strict.map { it.chunkId.value }, extra.map { it.chunkId.value }))
                .mapNotNull { entry -> byId[ChunkId(entry.id)]?.copy(score = entry.score) }
                .take(k)
        }
        return candidates
    }

    /** The stored context for a resumable forced reindex; null when absent or produced by another model. */
    suspend fun documentContext(docId: Long, model: String): DocumentContext? = db.withDriver { brainDb ->
        brainDb.ragQueries.existingDocumentContext(docId, model).executeAsOneOrNull()?.let { row ->
            val origin = ContextOrigin.entries.firstOrNull { it.wire == row.context_origin } ?: ContextOrigin.FALLBACK
            DocumentContext(row.context_text, row.context_model ?: model, origin)
        }
    }

    /** The stored questions for a resumable forced reindex; null when absent or produced by another model. */
    suspend fun documentQuestions(docId: Long, model: String): DocumentQuestions? = db.withDriver { brainDb ->
        brainDb.ragQueries.existingDocumentQuestions(docId, model).executeAsOneOrNull()?.let { row ->
            DocumentQuestions(row.questions_text, row.questions_model ?: model)
        }
    }

    /** Each ranked card contributes its document's nearest chunk to the candidate pool. */
    suspend fun searchDocumentCards(
        queryEmbedding: FloatArray,
        embedModel: String,
        k: Int = DEFAULT_K,
    ): List<Hit> = db.withDriver { brainDb ->
        val candidates = maxOf(k * CANDIDATE_FACTOR, MIN_CANDIDATES)
        brainDb.ragQueries.searchDocumentCards(
            queryEmbedding.toVectorText(),
            embedModel,
            candidates,
            k.toLong(),
        ).executeAsList().map {
            Hit(
                chunkId = ChunkId(it.id),
                docId = DocId(it.doc_id),
                uri = it.uri,
                title = it.title,
                heading = it.heading,
                ordinal = it.ordinal,
                content = it.content,
                score = Rrf.contribution(it.card_rank.toInt()),
                vectorRank = null,
                textRank = null,
                similarity = it.sim,
            )
        }
    }

    /** Three independent queries, three pooled connections, one typed graph. */
    suspend fun stats(): RagStats = kap(::RagStats)
        .with { documents from db.withDriver { it.ragQueries.countDocuments().executeAsOne() } }
        .with { chunks from db.withDriver { it.ragQueries.countChunks().executeAsOne() } }
        .with {
            bySource from db.withDriver { brainDb ->
                brainDb.ragQueries.documentsBySource().executeAsList().associate { it.source to it.n }
            }
        }
        .evalGraph()

    companion object {
        const val DEFAULT_K = 5
        const val CANDIDATE_FACTOR = 4
        const val MIN_CANDIDATES = 50

        /** The relaxed leg reaches deeper: its rank is noisier, and coverage sorting runs after the fetch. */
        const val RELAXED_CANDIDATE_FACTOR = 10
        const val MIN_RELAXED_CANDIDATES = 500

        /**
         * The card leg's top result only. The three-run DocCard A/B measured
         * equal-depth document votes displacing five correct chunk targets
         * (16 -> 14); a trace replay with one vote per query text recovered
         * four of them. Candidate recall stays a chunk-first problem.
         */
        const val DOCUMENT_LEG_DEPTH = 1

        /** The fusion constant lives in the pure core ([Rrf]); the SQL below is its executable twin. */
        const val RRF_K = Rrf.K

        // Two ranked legs, one fused list: 1/(RRF_K + rank) summed per chunk,
        // plus the curated vote (see [Curated]) — the same literal as Rag.sq
        // searchRag, which is the SQL that actually runs; this twin documents
        // it in Kotlin and the equivalence IT pins the two together.
        // `sim` (1 - vec.dist) rides out with the hit — the confidence
        // floor's signal (see Rag.sq searchRag).
        // Parameters: 1 query vector, 2 embed model, 3 candidates per leg, 4 query text, 5 k.
        // The vector leg is an exact scan (the 1-row params CTE hides the constant from
        // the HNSW planner); exact beats approximate until the corpus outgrows it.
        val SEARCH = """
            WITH params AS (
              SELECT ?::vector AS qv, ?::text AS model, ?::int AS n, websearch_to_tsquery('simple', ?) AS tsq
            ), vec AS (
              SELECT id, row_number() OVER (ORDER BY dist, id) AS r FROM (
                SELECT c.id, c.embedding <=> p.qv AS dist
                FROM chunks c, params p WHERE c.embed_model = p.model
                ORDER BY dist, c.id LIMIT (SELECT n FROM params)
              ) top
            ), fts AS (
              SELECT id, row_number() OVER (ORDER BY rank DESC, id) AS r FROM (
                SELECT c.id, ts_rank_cd(c.indexed_tsv, p.tsq) AS rank
                FROM chunks c, params p
                WHERE c.embed_model = p.model AND c.content_tsv @@ p.tsq
                ORDER BY rank DESC, c.id LIMIT (SELECT n FROM params)
              ) top
            ), fused AS (
              SELECT l.id,
                     SUM(1.0 / ($RRF_K + l.r))
                       + CASE WHEN d.uri LIKE '${Curated.LIKE}' THEN ${Rrf.CURATED_VOTE} ELSE 0.0 END AS score
              FROM (SELECT id, r FROM vec UNION ALL SELECT id, r FROM fts) l
              JOIN chunks ck ON ck.id = l.id
              JOIN documents d ON d.id = ck.doc_id
              GROUP BY l.id, d.uri
            )
            SELECT c.id, c.doc_id, d.uri, d.title, c.heading, c.ordinal, c.content, f.score,
                   (SELECT r FROM vec WHERE vec.id = c.id) AS vec_rank,
                   (SELECT r FROM fts WHERE fts.id = c.id) AS fts_rank
            FROM fused f
            JOIN chunks c ON c.id = f.id
            JOIN documents d ON d.id = c.doc_id
            ORDER BY f.score DESC, c.id
            LIMIT ?
        """
    }
}
