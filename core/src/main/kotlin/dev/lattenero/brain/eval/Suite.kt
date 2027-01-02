package dev.lattenero.brain.eval

import dev.lattenero.brain.json.JsonValues
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

private const val INVALID_SUITE_LINE = "suite %s is not valid: %s"

/** A suite is malformed or unknown: a versioned file problem, never a model problem. */
class EvalSuiteException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** What a suite measures, which also decides the matrix axis. */
@Serializable
enum class EvalKind {
    /** rank@5 of the expected document under hybrid retrieval (the shipped gate). */
    @SerialName("recall")
    RECALL,

    /** Does the chat model return a schema-valid extraction with the expected content? */
    @SerialName("extraction")
    EXTRACTION,

    /** Does the composed answer cite the expected document and state the expected fact? */
    @SerialName("grounded")
    GROUNDED,

    /** Does the verdict judge call the reconcile unit's pair right — and does the state land? */
    @SerialName("contradiction")
    CONTRADICTION,

    /** Does memory search return the expected memory — and does the graph carry its related? */
    @SerialName("memory")
    MEMORY,

    /**
     * The production rag_query log, judge-graded: every case is a real query
     * the HTTP boundary served, relevance decided over the logged evidence.
     * It has no suite file — it reads the log, it never runs as a suite.
     */
    @SerialName("usage")
    USAGE,

    /**
     * The bot's completed turns, judge-graded on a rubric (plan v2 T1): the
     * daily quality number for the REPLIES, not the retrieval. It reads the
     * bus past a cursor state file — it never runs as a suite.
     */
    @SerialName("shadow")
    SHADOW,
    ;

    /** Recall and memory rank embeddings; the rest measure the chat model. */
    val axis: EvalAxis
        get() = if (this == RECALL || this == MEMORY) EvalAxis.EMBED else EvalAxis.CHAT

    /** The lowercase name used in reports, artifacts and the CLI. */
    val label: String
        get() = name.lowercase()

    /** Suites that run against a fresh throwaway database (everything but extraction). */
    val usesFreshDatabase: Boolean
        get() = this != EXTRACTION && this != USAGE && this != SHADOW

    /** Only the retrieval suites index the fixture corpus; the memory legs seed their own rows. */
    val indexesCorpus: Boolean
        get() = this == RECALL || this == GROUNDED

    /** Only retrieval suites need the fixture corpus indexed in a fresh database. */
    val needsCorpus: Boolean
        get() = usesFreshDatabase

    /** The turn this suite prices: what the bot spends a model call on. */
    val turn: String
        get() = when (this) {
            RECALL -> "retrieval (embedding a query)"
            EXTRACTION -> "memory extraction (one chat call per turn)"
            GROUNDED -> "answer composition (one chat call per answered turn)"
            CONTRADICTION -> "reconcile verdict (one chat call per near-duplicate pair)"
            MEMORY -> "memory recall (embedding a query + the graph traversal)"
            USAGE -> "usage grading (one judge call per logged query)"
            SHADOW -> "shadow grading (one judge call per completed bot turn)"
        }
}

/** The config knob a matrix replaces: the embedding model or the chat model. */
@Serializable
enum class EvalAxis {
    @SerialName("embed")
    EMBED,

    @SerialName("chat")
    CHAT,
    ;

    /** How an axis is spelled on the command line, in reports and in error messages. */
    val label: String
        get() = if (this == EMBED) "embed" else "chat"
}

/** One case, discriminated by `"type"` in the suite file. */
@Serializable
sealed interface EvalCase {
    val id: String
    val kind: EvalKind

    fun recallOrNull(): RecallCase? = null
    fun groundedOrNull(): GroundedCase? = null
    fun extractionOrNull(): ExtractionCase? = null
    fun contradictionOrNull(): ContradictionCase? = null
    fun memoryOrNull(): MemoryCase? = null
}

@Serializable
@SerialName("recall")
data class RecallCase(
    override val id: String,
    val question: String,
    /** The canonical answer-owning document; the exact-URI columns stay keyed to this one. */
    val uri: String,
    /** Other documents that validly answer the same question; answer@5 accepts any one. */
    val alternateUris: List<String> = emptyList(),
    /** Optional support facts: if the top hit contains any needle, it really answers the question. */
    val needles: List<String> = emptyList(),
) : EvalCase {
    override val kind: EvalKind get() = EvalKind.RECALL
    override fun recallOrNull(): RecallCase = this

    /** Canonical first, then the curated alternatives. */
    val expectedUris: List<String> get() = listOf(uri) + alternateUris
}

@Serializable
@SerialName("grounded")
data class GroundedCase(
    override val id: String,
    val question: String,
    val uri: String,
    val needles: List<String>,
    val k: Int = DEFAULT_GROUNDED_K,
    /** Other documents that validly support the same answer; any one citation counts. */
    val alternateUris: List<String> = emptyList(),
) : EvalCase {
    override val kind: EvalKind get() = EvalKind.GROUNDED
    override fun groundedOrNull(): GroundedCase = this

    val expectedUris: List<String> get() = listOf(uri) + alternateUris

    companion object {
        const val DEFAULT_GROUNDED_K = 5
    }
}

@Serializable
@SerialName("extraction")
data class ExtractionCase(
    override val id: String,
    val prompt: String,
    val reply: String,
    val expect: ExtractionExpect,
    val title: String = "",
    val tools: List<String> = emptyList(),
) : EvalCase {
    override val kind: EvalKind get() = EvalKind.EXTRACTION
    override fun extractionOrNull(): ExtractionCase = this
}

/**
 * One reconcile pair: the two claims are seeded raw (no dedup) into the fresh
 * eval database, the judge calls the pair, [dev.lattenero.brain.memory.MemoryReconcile]
 * decides, the action lands on the store — and the case grades BOTH the verdict
 * word and the state effect (invalidation, merge or nothing).
 */
@Serializable
@SerialName("contradiction")
data class ContradictionCase(
    override val id: String,
    val oldFact: String,
    val newFact: String,
    /** same | supersede | distinct — the verdict a good judge must return. */
    val expectedVerdict: String,
) : EvalCase {
    override val kind: EvalKind get() = EvalKind.CONTRADICTION
    override fun contradictionOrNull(): ContradictionCase = this
}

/**
 * One memory-recall case: the content is seeded as a real memory, the question
 * runs through [dev.lattenero.brain.memory.MemoryService.search] (hybrid ranking
 * + graph traversal), and the case grades the hit's rank plus — when
 * [relatedNeedle] is set — that the `related` field carries a connected memory.
 */
@Serializable
@SerialName("memory")
data class MemoryCase(
    override val id: String,
    /** The memory text seeded into the store (the case's target row). */
    val content: String,
    val question: String,
    /** A needle the expected hit's content must contain (case-insensitive). */
    val expect: String,
    /** When set, some `related` entry's content must contain this needle. */
    val relatedNeedle: String? = null,
    /** Facts that must be seeded too, for multi-session and temporal cases. */
    val context: List<String> = emptyList(),
    /** Abstention: the needle must NOT appear in any returned memory. */
    val expectAbsent: Boolean = false,
    val k: Int = DEFAULT_MEMORY_K,
) : EvalCase {
    override val kind: EvalKind get() = EvalKind.MEMORY
    override fun memoryOrNull(): MemoryCase = this

    companion object {
        const val DEFAULT_MEMORY_K = 5
    }
}

/**
 * What a good extraction of the transcript looks like. Groups pass when ANY
 * item contains ANY needle (case-insensitive, whitespace-normalized), so a
 * paraphrase is not punished and a hallucination is: the needle is a fact of
 * the turn, not a phrasing.
 */
@Serializable
data class ExtractionExpect(
    val factsAny: List<String> = emptyList(),
    val decisionsAny: List<String> = emptyList(),
    val preferencesAny: List<String> = emptyList(),
    val summaryRequired: Boolean = true,
    /** A turn with nothing durable: every group must come back empty. */
    val empty: Boolean = false,
)

/**
 * A versioned eval suite: cases plus the gate they are graded against. Lives
 * in `evals/suites` (JSON files, copied to the classpath at build time), so a
 * new question, a new expected fact or a different gate is a reviewable diff,
 * not a code change.
 */
@Serializable
data class EvalSuite(
    val name: String,
    val kind: EvalKind,
    /** The canonical-URI rank@5 gate; reported exactly as declared, never relaxed by the columns below. */
    val gate: Double,
    /** Product gate over multi-URI answer@5: any curated document answering the question counts. */
    val answerGate: Double? = null,
    /** Product gate over evidence-bearing top-5 hits: the retrieved context really contains the answer. */
    val evidenceGate: Double? = null,
    /** Optional second gate over evidence-bearing candidates at depth 50 (multi-URI/needle reach). */
    val candidateGate: Double? = null,
    val cases: List<EvalCase>,
    val description: String = "",
    /**
     * The agentic loop ([MultiHop]): the recall cases' questions decompose
     * into independent sub-queries and every leg fuses. A versioned-file
     * decision like the gate — the suite's own text says which stage ran.
     */
    val iterate: Boolean = false,
    /**
     * A recall suite over the PRODUCTION store: no throwaway database and no
     * fixture corpus — the questions meet what the brain really holds. The
     * shipped suites index a fixture so CI needs no deployment; a live suite is
     * the number of the deployed brain (a `uri` is matched as a path suffix,
     * so one file reads the same on every machine). Recall and grounded only.
     */
    val live: Boolean = false,
) {
    val axis: EvalAxis get() = kind.axis

    /** Fails loudly on a suite file that cannot be graded; returns this suite for chaining. */
    fun validate(): EvalSuite {
        requireHeader()
        requireCases()
        requireLive()
        return this
    }

    private fun requireHeader() {
        if (name.isBlank()) throw EvalSuiteException("a suite needs a name")
        if (gate !in 0.0..1.0) throw EvalSuiteException("$name: gate must be within 0.0..1.0, got $gate")
        requireCandidateGate()
    }

    private fun requireCandidateGate() {
        listOf(
            "answerGate" to answerGate,
            "evidenceGate" to evidenceGate,
            "candidateGate" to candidateGate,
        ).forEach { (gateName, threshold) ->
            threshold?.let {
                if (it !in 0.0..1.0) throw EvalSuiteException("$name: $gateName must be within 0.0..1.0, got $it")
            }
        }
    }

    private fun requireLive() {
        if (live && kind != EvalKind.RECALL && kind != EvalKind.GROUNDED) {
            throw EvalSuiteException("$name: only recall and grounded suites can run live")
        }
    }

    private fun requireCases() {
        if (cases.isEmpty()) throw EvalSuiteException("$name: no cases")
        val duplicates = cases.groupBy { it.id }.filterValues { it.size > 1 }.keys
        if (duplicates.isNotEmpty()) throw EvalSuiteException("$name: duplicate case ids ${duplicates.sorted()}")
        cases.forEach { requireCase(it) }
        cases.mapNotNull { it.groundedOrNull() }.forEach { requireGrounded(it) }
        cases.mapNotNull { it.recallOrNull() }.forEach { requireRecall(it) }
        cases.mapNotNull { it.contradictionOrNull() }.forEach { requireContradiction(it) }
        cases.mapNotNull { it.memoryOrNull() }.forEach { requireMemory(it) }
    }

    private fun requireCase(case: EvalCase) {
        if (case.id.isBlank()) throw EvalSuiteException("$name: a case has a blank id")
        if (case.kind != kind) {
            throw EvalSuiteException("$name: case ${case.id} does not match the suite kind '${kind.label}'")
        }
    }

    private fun requireContradiction(case: ContradictionCase) {
        if (case.expectedVerdict !in VERDICT_WORDS) {
            throw EvalSuiteException(
                "$name: contradiction case ${case.id} expects '${case.expectedVerdict}' " +
                    "but the verdict words are ${VERDICT_WORDS}",
            )
        }
        if (case.oldFact.isBlank() || case.newFact.isBlank()) {
            throw EvalSuiteException("$name: contradiction case ${case.id} has a blank fact")
        }
    }

    private fun requireMemory(case: MemoryCase) {
        if (case.expect.isBlank()) {
            throw EvalSuiteException("$name: memory case ${case.id} needs an expect needle")
        }
        if (case.k < 1) throw EvalSuiteException("$name: memory case ${case.id} has k < 1")
    }

    private fun requireGroundedUris(case: GroundedCase) {
        if (case.uri.isBlank() || case.alternateUris.any { it.isBlank() }) {
            throw EvalSuiteException("$name: grounded case ${case.id} has a blank expected uri")
        }
        val duplicate = case.expectedUris.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (duplicate.isNotEmpty()) {
            throw EvalSuiteException("$name: grounded case ${case.id} repeats expected uris ${duplicate.sorted()}")
        }
    }

    private fun requireGrounded(case: GroundedCase) {
        requireGroundedUris(case)
        if (case.needles.isEmpty()) {
            throw EvalSuiteException("$name: grounded case ${case.id} needs at least one needle to verify its answer")
        }
        if (case.k < 1) throw EvalSuiteException("$name: grounded case ${case.id} has k < 1")
    }

    private fun requireRecall(case: RecallCase) {
        if (case.uri.isBlank() || case.alternateUris.any { it.isBlank() }) {
            throw EvalSuiteException("$name: recall case ${case.id} has a blank expected uri")
        }
        val duplicate = case.expectedUris.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (duplicate.isNotEmpty()) {
            throw EvalSuiteException("$name: recall case ${case.id} repeats expected uris ${duplicate.sorted()}")
        }
    }

    companion object {
        const val DEFAULT = "recall-core"

        /** The reconcile verdict words a suite may expect (Verdict's wire vocabulary). */
        val VERDICT_WORDS = listOf("same", "supersede", "distinct")

        // Suite names are named values: one home each (owner law 2026-12-11).
        private const val SUITE_RECALL_CORE = "recall-core"
        private const val SUITE_EXTRACTION_CORE = "extraction-core"
        private const val SUITE_GROUNDED_CITATION = "grounded-citation"
        private const val SUITE_CONTRADICTION_CORE = "contradiction-core"
        private const val SUITE_MEMORY_CORE = "memory-core"
        private const val SUITE_MEMORY_MULTI_SESSION = "memory-multi-session"
        private const val SUITE_MEMORY_TEMPORAL = "memory-temporal"
        private const val SUITE_MEMORY_ABSTENTION = "memory-abstention"
        private const val SUITE_REAL_QUESTIONS = "real-questions"
        private const val SUITE_MULTI_HOP = "multi-hop"
        private const val SUITE_CANON_RECALL = "canon-recall"
        private const val SUITE_GO_RECALL = "go-recall"
        private const val SUITE_PRODUCTION_RECALL = "production-recall"
        private const val SUITE_NAMING_RECALL = "naming-recall"
        private const val SUITE_NAMING_ANSWER = "naming-answer"
        private const val SUITE_INTENT_CONCEPTS = "intent-concepts"
        private const val SUITE_NUSHELL_RECALL_128 = "nushell-recall-128"
        private const val SUITE_KOTLIN_RECALL_128 = "kotlin-recall-128"
        private const val SUITE_HASKELL_RECALL_128 = "haskell-recall-128"
        private const val SUITE_THEORY_RECALL_128 = "theory-recall-128"
        private const val SUITE_FP_RECALL_128 = "fp-recall-128"
        private const val SUITE_SCRIPTS_RECALL_128 = "scripts-recall-128"
        private const val SUITE_REPOS_RECALL_128 = "repos-recall-128"

        /** The suites shipped inside the jar; a test keeps this list and the directory in sync. */
        val SHIPPED = listOf(
            SUITE_RECALL_CORE,
            SUITE_EXTRACTION_CORE,
            SUITE_GROUNDED_CITATION,
            SUITE_CONTRADICTION_CORE,
            SUITE_MEMORY_CORE,
            SUITE_MEMORY_MULTI_SESSION,
            SUITE_MEMORY_TEMPORAL,
            SUITE_MEMORY_ABSTENTION,
            SUITE_REAL_QUESTIONS,
            SUITE_MULTI_HOP,
            SUITE_CANON_RECALL,
            SUITE_GO_RECALL,
            SUITE_PRODUCTION_RECALL,
            SUITE_NAMING_RECALL,
            SUITE_NAMING_ANSWER,
            SUITE_INTENT_CONCEPTS,
            SUITE_NUSHELL_RECALL_128,
            SUITE_KOTLIN_RECALL_128,
            SUITE_HASKELL_RECALL_128,
            SUITE_THEORY_RECALL_128,
            SUITE_FP_RECALL_128,
            SUITE_SCRIPTS_RECALL_128,
            SUITE_REPOS_RECALL_128,
        )
    }
}

/** Loading and parsing: a name resolves on the classpath, a path on disk wins. */
object EvalSuites {
    const val DIR = "eval/suites"

    fun load(spec: String): EvalSuite {
        val trimmed = spec.trim()
        if (trimmed.isEmpty()) throw EvalSuiteException("empty suite name")
        val file = Path.of(trimmed)
        val text = if (Files.isRegularFile(file)) {
            Files.readString(file)
        } else {
            val resource = if (trimmed.endsWith(".json")) "$DIR/$trimmed" else "$DIR/$trimmed.json"
            val loader = ClassLoader.getSystemClassLoader()
            loader.getResourceAsStream(resource)?.bufferedReader()?.use { it.readText() }
                ?: throw EvalSuiteException(
                    "unknown suite '$spec': no $resource on the classpath " +
                        "(shipped: ${EvalSuite.SHIPPED.joinToString()}) and no such file on disk",
                )
        }
        return parse(text, trimmed).validate()
    }

    fun parse(text: String, source: String): EvalSuite =
        JsonValues.decode(text, EvalSuite.serializer(), strict = true).getOrElse { e ->
            throw EvalSuiteException(
                INVALID_SUITE_LINE.format(Locale.ROOT, source, e.message?.lineSequence()?.firstOrNull()),
                e,
            )
        }

    /** Every shipped suite, for the CLI's usage and the docs. */
    fun shipped(): List<EvalSuite> = EvalSuite.SHIPPED.map { load(it) }
}
