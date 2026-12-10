package dev.lattenero.brain.eval

import dev.lattenero.brain.TestDatabase
import dev.lattenero.brain.TestEnv
import dev.lattenero.brain.db.Database
import dev.lattenero.brain.rag.Corpus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Instant

@Serializable
private data class EvalRunnerRecallCases(val cases: List<RecallCase>)

@Serializable
private data class EvalRunnerGroundedCases(val cases: List<GroundedCase>)

/** The cheap gate against the real local model: a fresh database, the shipped corpus, the shipped suite. */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EvalRunnerIT {

    @BeforeAll
    fun up() {
        TestEnv.needPostgres()
        TestEnv.needOllama()
    }

    private fun suiteText(name: String): String {
        val stream = requireNotNull(ClassLoader.getSystemResourceAsStream("${EvalSuites.DIR}/$name.json")) {
            "missing shipped suite $name"
        }
        return stream.bufferedReader().use { it.readText() }
    }

    private val suiteJson = Json { ignoreUnknownKeys = true }

    private fun recallCases(name: String): List<RecallCase> =
        suiteJson.decodeFromString<EvalRunnerRecallCases>(suiteText(name)).cases

    private fun groundedCases(name: String): List<GroundedCase> =
        suiteJson.decodeFromString<EvalRunnerGroundedCases>(suiteText(name)).cases

    @Test
    fun `the recall gate passes and lands in eval_runs with its metrics`() {
        val config = TestDatabase.config("evalrunner", provider = "ollama")
        // The clock is injected (plan E7): a fixed wall instant and a test source that never advances
        // measure zero — any real System.currentTimeMillis read inside would break both assertions.
        val startedAt = Instant.parse("2026-11-03T12:00:00Z")
        val suite = EvalSuites.load(EvalSuite.DEFAULT)
        val report = runBlocking {
            EvalRunner(
                config,
                suite,
                EvalOptions(gate = 0.9, timeSource = kotlin.time.TestTimeSource(), wallClock = { startedAt }),
            ).run()
        }
        assertThat(report.suite).isEqualTo("recall-core")
        assertThat(report.kind).isEqualTo(EvalKind.RECALL)
        assertThat(report.axis).isEqualTo(EvalAxis.EMBED)
        assertThat(report.total).isEqualTo(33)
        assertThat(report.provider).isEqualTo("ollama")
        assertThat(report.model).isEqualTo(TestEnv.base.ollamaModel)
        assertThat(report.passed)
            .withFailMessage(report.cases.filter { !it.ok }.joinToString { it.id })
            .isGreaterThanOrEqualTo(18)
        assertThat(report.ok).isTrue()
        assertThat(report.startedAt).isEqualTo(startedAt.toString())
        assertThat(report.durationMs).isZero
        assertThat(report.cases).allSatisfy({ assertThat(it.tokensEstimated).isTrue() })
        assertThat(report.metrics.costKnown).isTrue()
        assertThat(report.metrics.costUsd).isZero()
        assertThat(report.metrics.supportChecked).isNotNull()
        assertThat(report.metrics.evidenceChecked).isNotNull()

        // The ledger row landed in the run's database (the same table serve reads).
        val stored = storedRuns(config, report.runId)
        assertThat(stored).hasSize(1)
        assertThat(stored.single().suite).isEqualTo("recall-core")
        assertThat(stored.single().kind).isEqualTo("recall")
        assertThat(stored.single().axis).isEqualTo("embed")
        assertThat(stored.single().passed).isEqualTo(report.passed)
        assertThat(stored.single().promptTokens).isEqualTo(report.metrics.promptTokens)
        assertThat(stored.single().ok).isTrue()

        val markdown = EvalRunner.markdown(report)
        assertThat(markdown)
            .contains("# eval: recall-core (recall)")
            .contains("${report.passed}/${report.total} passed")
            .contains("latency p50")
            .contains("evidence support@5")
            .contains("| case | question | expected | rank@5 | answer@5 | candidate@50 | evidence@50 | top hit | support@1 | support@5 |")
    }

    @Test
    fun `the shipped suites cover the shipped corpus and parse from the classpath`() {
        val suites = EvalSuites.shipped()
        assertThat(suites.map { it.name }).containsExactlyElementsOf(EvalSuite.SHIPPED)
        val stream = requireNotNull(ClassLoader.getSystemResourceAsStream("eval/corpus/index.txt")) {
            "missing eval corpus index"
        }
        val corpus = stream.bufferedReader().use { reader ->
            reader.readLines().filter { it.endsWith(".md") }.toSet()
        }
        // EVERY recall suite must target the shipped corpus (the
        // real-questions suite joined recall-core; both are usage-gates over
        // the same docs), and the curated gate keeps its exact size. A LIVE
        // suite asks the production store instead: its uris are path suffixes
        // of real notes, never names of the fixture.
        suites.filter { it.kind == EvalKind.RECALL && !it.live }.forEach { recall ->
            recallCases(recall.name).forEach { case ->
                assertThat(case.uri.substringAfterLast('/')).isIn(corpus)
            }
        }
        assertThat(suites.filter { it.live }.map { it.name }).containsExactly(
            "canon-recall",
            "production-recall",
            "naming-recall",
            "naming-answer",
            "intent-concepts",
        )
        // The canon-recall jurisdiction grew with the rungs (plan §5: every
        // rung adds its per-language eval case): the Canon, the Theory and
        // the two language canon-maps — real notes, never the fixture.
        recallCases("canon-recall").forEach { case ->
            assertThat(case.uri).matches(
                "/(haskell-kb/notes/concepts|theory-kb/notes/category-theory|kotlin-kb/notes|nushell-kb/notes)/[a-z0-9-]+\\.md",
            )
        }
        // production-recall carries the fixture suites' questions against the
        // LIVE store. Its expected uri is the production source that OWNS the
        // answer — a markdown note, a Kotlin source, a Python driver or a
        // Nushell script — so the shape check is "absolute indexed text path",
        // never the fixture's original *.md basename.
        val productionCases = recallCases("production-recall")
        productionCases.forEach { case ->
            assertThat(case.uri).startsWith("/")
            assertThat(case.uri.substringAfterLast('.')).isIn(Corpus.TEXT_EXTENSIONS)
            assertThat(case.alternateUris).allSatisfy { alternate ->
                assertThat(alternate).startsWith("/")
                assertThat(alternate.substringAfterLast('.')).isIn(Corpus.TEXT_EXTENSIONS)
            }
        }
        // 59 evidence-bearing carried cases plus 181 source-question cases
        // whose labels carry no evidence needles.
        assertThat(productionCases.count { it.needles.isNotEmpty() }).isEqualTo(59)
        assertThat(productionCases.count { it.needles.isEmpty() }).isEqualTo(181)
        assertThat(suites.first { it.name == "recall-core" }.cases).hasSize(33)
        groundedCases("grounded-citation").forEach { case ->
            assertThat(case.uri.substringAfterLast('/')).isIn(corpus)
            assertThat(case.needles).isNotEmpty
        }
    }

    private fun storedRuns(config: dev.lattenero.brain.config.Config, runId: String): List<StoredRun> =
        Database(config).use { db ->
            runBlocking {
                EvalLedger(db, config.embedDim).latest(limit = EvalLedger.MAX_LIMIT).filter { it.runId == runId }
            }
        }
}
