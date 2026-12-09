package dev.lattenero.brain.rag

import java.sql.SQLException

/** One retrieval leg's ordered hits: a query text's chunk list or document-card list. */
internal data class LegHits(
    val role: QueryExpansion.LegRole,
    val text: String,
    val hits: RankedHits,
)

/** A chunk with the RRF score the chunk-level fusion gave it. */
internal data class ScoredChunk(val hit: Hit, val score: FusedScore)

/**
 * The document as a candidate answer: the unit a citation names. Its score is
 * a SECOND RRF level, summed from the document's best rank in each retrieval
 * leg; a document never gains by repeating chunks inside one leg.
 */
internal data class DocumentCandidate(
    val docId: DocId,
    val uri: String,
    val documentScore: DocumentScore,
    /** The best chunk's fused score: the strongest single piece of evidence the document owns. */
    val bestChunkScore: FusedScore,
    val chunks: DocumentChunks,
    /** The document's display title, used only for exact-token promotion. */
    val title: String = "",
)

/**
 * Hierarchical fusion: chunks decide which evidence to cite, documents decide
 * which answers reach the top five. A file with four good chunks gets ONE
 * document vote, not four; a document recalled by the original query, the
 * restatement and the card leg gets three independent votes.
 */
internal object DocumentFusion {
    fun rank(found: RetrievedLegs, chunkScores: ChunkScores): DocumentCandidates {
        val chunksByDoc = LinkedHashMap<DocId, LinkedHashMap<ChunkId, Hit>>()
        val ranksByDoc = HashMap<DocId, MutableList<Int>>()
        for (leg in found) {
            val bestRank = HashMap<DocId, Int>()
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
                title = chunks.values.first().title,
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
 * The final selection law. A unique exact name leads; otherwise the strongest
 * fused chunk outranks full-document prose coverage, which breaks ties before
 * leg breadth. Coverage may refine evidence, never displace a stronger fused
 * candidate. Distinct documents come next, one best chunk each. A second chunk from a document is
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
        exactTerms: List<String> = emptyList(),
    ): Selection = if (k <= 0 || candidates.isEmpty()) {
        emptyList()
    } else {
        val ordered = ordered(candidates, terms, coverage, exactTerms)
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
        exactTerms: List<String>,
    ): DocumentCandidates {
        val exactScores = candidates.associate { it.docId to ExactQueryTerms.score(exactTerms, it.title, it.uri) }
        val bestExact = exactScores.values.maxOrNull() ?: 0
        val promoteExact = bestExact > 0 && exactScores.count { it.value == bestExact } == 1
        return candidates.sortedWith(
            compareByDescending<DocumentCandidate> { if (promoteExact) exactScores[it.docId] ?: 0 else 0 }
                .thenByDescending { it.bestChunkScore }
                .thenByDescending { coverage[it.docId] ?: 0 }
                .thenByDescending { it.documentScore }
                .thenByDescending { document ->
                    bestChunk(document, terms, emptySet())
                        ?.let { lexicalCoverage(it.hit.content, terms) } ?: 0
                }
                .thenBy { it.docId },
        )
    }

    private fun extraChunks(
        ordered: DocumentCandidates,
        first: Selection,
        terms: Terms,
    ): Selection {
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
        already: Selection,
        need: Int,
        terms: Terms,
    ): Selection {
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
        used: UsedChunks,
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
            reader.contents(documents.map { it.docId.value }.toSet())
                .entries.associate { (id, text) -> DocId(id) to lexicalCoverage(text, terms) }
        } catch (e: SQLException) {
            onFailure(e.message ?: "SQLException")
            emptyMap()
        }
    }
}
