package dev.lattenero.brain.rag

import kotlinx.serialization.Serializable

/**
 * The named raw types of the retrieval core. Each alias documents the role of
 * a primitive or container that a bare Long, Double or List cannot express,
 * and the chain ends at one base name: change `Id` and every id follows.
 *
 * These are Kotlin type aliases: transparent, zero cost, and not a safety
 * barrier. `ChunkId` and `DocId` are the same type to the compiler; nominal
 * distinction needs @JvmInline value classes, a separate decision.
 */

/** The base id representation: one place to change Long for UUID or String. */
typealias Id = Long

/** `chunks.id`: one indexed passage. Nominal, so a DocId can never stand in. */
@Serializable
@JvmInline
value class ChunkId(val value: Id) : Comparable<ChunkId> {
    override fun compareTo(other: ChunkId): Int = value.compareTo(other.value)
}

/** `documents.id`: the unit a citation names. Nominal, so a ChunkId can never stand in. */
@Serializable
@JvmInline
value class DocId(val value: Id) : Comparable<DocId> {
    override fun compareTo(other: DocId): Int = value.compareTo(other.value)
}

/** A chunk's fused RRF score from the chunk-level fusion over the legs. */
typealias FusedScore = Double

/** A document's RRF sum across the legs: the second fusion level. */
internal typealias DocumentScore = Double

/** The vector cosine similarity; null on FTS-only hits. */
typealias Similarity = Double

/** How many distinct coverage terms a full document's text contains. */
internal typealias CoverageCount = Int

/** The maximum characters of one chunk shown to the reranker. */
typealias SnippetChars = Int

/** A zero-based character offset candidates are anchored around. */
internal typealias WindowStart = Int

/** How many chunks each leg may propose before selection; zero follows public k. */
typealias LegDepth = Int

/** How many candidates the listwise model orders before the public k cut. */
typealias ListwiseDepth = Int

/** How many candidates the cross-encoder ranks before it selects the public k. */
typealias CrossDepth = Int

/** How many independent query legs may retrieve at once. */
typealias LegConcurrency = Int

/** The legs one retrieval found, in pipeline order. */
internal typealias RetrievedLegs = List<LegHits>

/** The hits one leg returned, ranked. */
internal typealias RankedHits = List<Hit>

/** The hits selected so far for the answer. */
internal typealias Selection = List<Hit>

/** The chunks a document owns, with their fused scores. */
internal typealias DocumentChunks = List<ScoredChunk>

/** The documents competing for the answer. */
internal typealias DocumentCandidates = List<DocumentCandidate>

/** The query's coverage terms. */
internal typealias Terms = List<String>

/** The query's exact identifiers: versions, constants and paths. */
internal typealias ExactTokens = List<String>

/** Chunk id to its fused RRF score. */
internal typealias ChunkScores = Map<ChunkId, FusedScore>

/** Document id to how many coverage terms its full text contains. */
internal typealias DocumentCoverageScores = Map<DocId, CoverageCount>

/** Chunks already taken by the selection. */
internal typealias UsedChunks = Set<ChunkId>
