package dev.lattenero.brain.rag

import java.sql.SQLException

/** The database chunk id (chunks.id): one indexed passage. */
internal typealias ChunkId = Long
/** The database document id (documents.id): the unit a citation names. */
internal typealias DocId = Long
/** A chunk's fused RRF score from the chunk-level fusion over the legs. */
internal typealias FusedScore = Double
/** How many distinct coverage terms a full document's text contains. */
internal typealias CoverageCount = Int

internal typealias FoundLegs = List<LegHits>
internal typealias Hits = List<Hit>
internal typealias ScoredChunks = List<ScoredChunk>
internal typealias DocumentCandidates = List<DocumentCandidate>
internal typealias Terms = List<String>
internal typealias ChunkScores = Map<ChunkId, FusedScore>
internal typealias DocumentCoverageScores = Map<DocId, CoverageCount>
internal typealias ChunkIds = Set<ChunkId>

/** One retrieval leg's ordered hits: a query text's chunk list or document-card list. */
internal data class LegHits(
    val role: QueryExpansion.LegRole,
    val text: String,
    val hits: Hits,
)

/** A chunk with the RRF score the chunk-level fusion gave it. */
internal data class ScoredChunk(val hit: Hit, val score: Double)

/**
 * The document as a candidate answer: the unit a citation names. Its score is
 * a SECOND RRF level, summed from the document's best rank in each retrieval
 * leg; a document never gains by repeating chunks inside one leg.
 */
internal data class DocumentCandidate(
    val docId: DocId,
    val uri: String,
    val documentScore: Double,
    /** The best chunk's fused score: the strongest single piece of evidence the document owns. */
    val bestChunkScore: Double,
    val chunks: ScoredChunks,
)

/**
 * Hierarchical fusion: chunks decide which evidence to cite, documents decide
 * which answers reach the top five. A file with four good chunks gets ONE
 * document vote, not four; a document recalled by the original query, the
 * restatement and the card leg gets three independent votes.
 */
internal object DocumentFusion {
    fun rank(found: FoundLegs, chunkScores: ChunkScores): DocumentCandidates {
        val chunksByDoc = LinkedHashMap<Long, LinkedHashMap<Long, Hit>>()
        val ranksByDoc = HashMap<Long, MutableList<Int>>()
        for (leg in found) {
            val bestRank = HashMap<Long, Int>()
            leg.hits.forEachIndexed { index, hit ->
                val chunks = chunksByDoc.getOrPut(hit.docId) { LinkedHashMap() }
                if (!chunks.containsKey(hit.chunkId)) chunks[hit.chunkId] = hit
                val rank = index + 1
                val current = bestRank[hit.docId]
                if (current == null || rank < current) bestRank[hit.docId] = rank
            }
            bestRank.forEach { (docId, rank) ->
                ranksByDoc.getOrPut(docId) { mutableListOf() } += rank
            }
        }
        return chunksByDoc.map { (docId, chunks) ->
            val scored = chunks.values
                .map { ScoredChunk(it, chunkScores[it.chunkId] ?: 0.0) }
                .sortedWith(chunkOrder(emptyList()))
            DocumentCandidate(
                docId = docId,
                uri = chunks.values.first().uri,
                documentScore = ranksByDoc[docId].orEmpty().sumOf { Rrf.contribution(it) },
                bestChunkScore = scored.maxOfOrNull { it.score } ?: 0.0,
                chunks = scored,
            )
        }.sortedWith(compareByDescending<DocumentCandidate> { it.documentScore }.thenBy { it.docId })
    }

    /** Coverage first is the selection rule; this order is only the neutral fallback. */
    fun chunkOrder(terms: Terms): Comparator<ScoredChunk> =
        compareByDescending<ScoredChunk> { lexicalCoverage(it.hit.content, terms) }
            .thenByDescending { it.score }
            .thenByDescending { it.hit.similarity ?: 0.0 }
            .thenBy { it.hit.chunkId }
}

/**
 * The final selection law. Coverage first (the document actually carries the
 * query's content terms), then best chunk score, then leg breadth. Distinct
 * documents come next, one best chunk each. A second chunk from a document is
 * allowed only when fewer than k documents exist, and only when it adds a
 * query term the first chunk lacks. This is diversity at the answer level, not
 * MMR at the topic level: the measured failure was four chunks of one file
 * crowding out a second answer.
 */
internal object DocumentSelection {
    fun select(
        candidates: DocumentCandidates,
        k: Int,
        terms: Terms,
        coverage: DocumentCoverageScores,
    ): Hits = if (k <= 0 || candidates.isEmpty()) {
        emptyList()
    } else {
        val ordered = ordered(candidates, terms, coverage)
        val first = ordered.mapNotNull { bestChunk(it, terms, emptySet())?.hit }.take(k)
        if (first.size >= k) {
            first
        } else {
            val extras = extraChunks(ordered, first, terms).take(k - first.size)
            val fill = fillRemaining(ordered, first + extras, k - first.size - extras.size, terms)
            first + extras + fill
        }
    }

    private fun ordered(
        candidates: DocumentCandidates,
        terms: Terms,
        coverage: DocumentCoverageScores,
    ): DocumentCandidates = candidates.sortedWith(
        compareByDescending<DocumentCandidate> { coverage[it.docId] ?: 0 }
            .thenByDescending { it.bestChunkScore }
            .thenByDescending { it.documentScore }
            .thenByDescending { document ->
                bestChunk(document, terms, emptySet())
                    ?.let { lexicalCoverage(it.hit.content, terms) } ?: 0
            }
            .thenBy { it.docId },
    )

    private fun extraChunks(
        ordered: DocumentCandidates,
        first: Hits,
        terms: Terms,
    ): Hits {
        val firstByDoc = first.associateBy { it.docId }
        val used = first.map { it.chunkId }.toSet()
        return ordered.asSequence()
            .filter { firstByDoc.containsKey(it.docId) }
            .mapNotNull { document ->
                val selected = firstByDoc[document.docId] ?: return@mapNotNull null
                document.chunks
                    .asSequence()
                    .filter { it.hit.chunkId !in used }
                    .sortedWith(DocumentFusion.chunkOrder(terms))
                    .firstOrNull { addsCoverage(selected, it.hit, terms) }
                    ?.hit
            }
            .toList()
    }

    private fun fillRemaining(
        ordered: DocumentCandidates,
        already: Hits,
        need: Int,
        terms: Terms,
    ): Hits {
        if (need <= 0) return emptyList()
        val used = already.map { it.chunkId }.toMutableSet()
        return ordered.asSequence()
            .flatMap { document -> document.chunks.sortedWith(DocumentFusion.chunkOrder(terms)).asSequence() }
            .filter { used.add(it.hit.chunkId) }
            .take(need)
            .map { it.hit }
            .toList()
    }

    private fun bestChunk(
        document: DocumentCandidate,
        terms: Terms,
        used: ChunkIds,
    ): ScoredChunk? = document.chunks
        .asSequence()
        .filter { it.hit.chunkId !in used }
        .minWithOrNull(DocumentFusion.chunkOrder(terms))

    private fun addsCoverage(first: Hit, next: Hit, terms: Terms): Boolean =
        terms.isEmpty() || terms.any { term ->
            !first.content.contains(term, ignoreCase = true) &&
                next.content.contains(term, ignoreCase = true)
        }
}

/** The coverage edge: one bounded read of the leading documents, degradable to no tie-break. */
internal object DocumentCoverage {
    suspend fun of(
        reader: DocumentTextReader?,
        documents: DocumentCandidates,
        terms: Terms,
        onFailure: (String) -> Unit,
    ): DocumentCoverageScores = if (reader == null || terms.isEmpty() || documents.isEmpty()) {
        emptyMap()
    } else {
        try {
            reader.contents(documents.map { it.docId }.toSet())
                .mapValues { (_, text) -> lexicalCoverage(text, terms) }
        } catch (e: SQLException) {
            onFailure(e.message ?: "SQLException")
            emptyMap()
        }
    }
}
