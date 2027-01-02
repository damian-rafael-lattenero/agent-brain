package dev.lattenero.brain.eval

import dev.lattenero.brain.rag.QueryExpansion
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@Serializable
private data class RecallCases(val cases: List<RecallCase>)

@Serializable
private data class GroundedCases(val cases: List<GroundedCase>)

class EvalSuitesTest {
    private fun suiteText(name: String): String {
        val stream = requireNotNull(ClassLoader.getSystemResourceAsStream("${EvalSuites.DIR}/$name.json")) {
            "missing shipped suite $name"
        }
        return stream.bufferedReader().use { it.readText() }
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun recallCases(name: String): List<RecallCase> =
        json.decodeFromString<RecallCases>(suiteText(name)).cases

    private fun groundedCases(name: String): List<GroundedCase> =
        json.decodeFromString<GroundedCases>(suiteText(name)).cases

    @Test
    fun `the shipped suites parse, validate and map to their axes`() {
        val suites = EvalSuites.shipped()
        assertThat(suites.map { it.name }).containsExactly(
            "recall-core",
            "extraction-core",
            "grounded-citation",
            "contradiction-core",
            "memory-core",
            "memory-multi-session",
            "memory-temporal",
            "memory-abstention",
            "real-questions",
            "multi-hop",
            "canon-recall",
            "go-recall",
            "production-recall",
            "naming-recall",
            "naming-answer",
            "intent-concepts",
            "nushell-recall-128",
            "kotlin-recall-128",
            "haskell-recall-128",
            "theory-recall-128",
            "fp-recall-128",
            "scripts-recall-128",
            "repos-recall-128",
        )
        assertThat(suites.map { it.kind }).containsExactly(
            EvalKind.RECALL,
            EvalKind.EXTRACTION,
            EvalKind.GROUNDED,
            EvalKind.CONTRADICTION,
            EvalKind.MEMORY,
            EvalKind.MEMORY,
            EvalKind.MEMORY,
            EvalKind.MEMORY,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.GROUNDED,
            EvalKind.GROUNDED,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
            EvalKind.RECALL,
        )
        assertThat(suites.map { it.axis }).containsExactly(
            EvalAxis.EMBED,
            EvalAxis.CHAT,
            EvalAxis.CHAT,
            EvalAxis.CHAT,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.CHAT,
            EvalAxis.CHAT,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
            EvalAxis.EMBED,
        )
        assertThat(suites.map { it.gate }).allSatisfy { assertThat(it).isBetween(0.0, 1.0) }
        suites.forEach { suite -> assertThat(suite.cases).isNotEmpty }
        assertThat(suites.first { it.kind == EvalKind.RECALL }.cases).hasSize(33)
        assertThat(suites.first { it.kind == EvalKind.CONTRADICTION }.cases).hasSize(8)
        assertThat(suites.first { it.kind == EvalKind.MEMORY }.cases).hasSize(10)
        // The agentic suite is the one whose questions decompose and fuse legs.
        assertThat(suites.first { it.name == "multi-hop" }.iterate).isTrue()
        assertThat(suites.first { it.name == "real-questions" }.iterate).isFalse()
        // Live suites meet the production store: the Canon, Go recall, the production
        // recall labels, and the two views of the owner's intent-to-concept prompts.
        assertThat(suites.first { it.name == "canon-recall" }.live).isTrue()
        assertThat(suites.first { it.name == "go-recall" }.live).isTrue()
        val production = suites.first { it.name == "production-recall" }
        assertThat(production.live).isTrue()
        assertThat(production.gate).isEqualTo(0.6)
        assertThat(production.answerGate).isEqualTo(0.7)
        assertThat(production.evidenceGate).isEqualTo(0.8)
        assertThat(production.candidateGate).isEqualTo(0.85)
        // Drift guard: 118 cases carry curated alternates after the 07/12 240-case expansion.
        assertThat(recallCases("production-recall").count { it.alternateUris.isNotEmpty() }).isEqualTo(118)
        val liveNames = listOf(
            "canon-recall", "go-recall", "production-recall", "naming-recall", "naming-answer", "intent-concepts",
            "nushell-recall-128", "kotlin-recall-128", "haskell-recall-128", "theory-recall-128",
            "fp-recall-128", "scripts-recall-128", "repos-recall-128",
        )
        assertThat(suites.filter { it.name !in liveNames }.map { it.live }).containsOnly(false)
        val namingRecall = suites.single { it.name == "naming-recall" }
        val namingAnswer = suites.single { it.name == "naming-answer" }
        assertThat(listOf(namingRecall.live, namingAnswer.live)).containsOnly(true)
        assertThat(listOf(namingRecall.gate, namingAnswer.gate)).containsOnly(1.0)
        val recallQuestions = recallCases("naming-recall").map { it.question }
        val answerQuestions = groundedCases("naming-answer").map { it.question }
        assertThat(answerQuestions).containsExactlyElementsOf(recallQuestions)
        val intent = suites.single { it.name == "intent-concepts" }
        assertThat(intent.live).isTrue()
        assertThat(intent.gate).isEqualTo(0.9)
        assertThat(intent.cases).hasSize(36)
        assertThat(intent.cases.count { it.id.startsWith("holdout-") }).isEqualTo(18)
    }

    @Test
    fun `an extraction suite cannot run live`() {
        val live = """
            {"name":"live","kind":"extraction","gate":0.5,"live":true,"cases":[
              {"type":"extraction","id":"one","prompt":"a","reply":"b","expect":{}}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(live, "live").validate() }
            .hasMessageContaining("only recall and grounded suites can run live")
    }

    @Test
    fun `only the measured production shapes change their coverage vocabulary`() {
        val cases = recallCases("production-recall")
        // 59 carried evidence cases plus 181 needle-free source-question cases.
        assertThat(cases).hasSize(240)
        assertThat(cases.drop(59)).hasSize(181)
        val intended = setOf(
            "memory-lifecycle-literal",
            "circuit-breaker-open-paraphrase",
            "migrator-lock-literal",
            "migrator-race-paraphrase",
            "memory-lifecycle-paraphrase",
        )
        // The vocabulary-drift guard belongs to the carried 59; the added
        // questions were never part of that measured contract.
        val (changed, unchanged) = cases.take(59).partition { it.id in intended }
        assertThat(changed.map { it.id }).containsExactlyInAnyOrderElementsOf(intended)
        changed.forEach { case ->
            assertThat(QueryExpansion.coverageText(case.question)).isNotEqualTo(case.question)
        }
        unchanged.forEach { case ->
            assertThat(QueryExpansion.coverageText(case.question))
                .withFailMessage("coverage changed for ${case.id}")
                .isEqualTo(case.question)
        }
    }

    @Test
    fun `a suite file on disk wins over the classpath`(@TempDir dir: Path) {
        val file = dir.resolve("mini.json")
        Files.writeString(
            file,
            """
            {"name":"mini","kind":"recall","gate":0.5,"cases":[
              {"type":"recall","id":"one","question":"where is the lock?","uri":"/migrator-lock.md"}
            ]}
            """.trimIndent(),
        )
        val suite = EvalSuites.load(file.toString())
        assertThat(suite.name).isEqualTo("mini")
        assertThat(suite.cases).hasSize(1)
        assertThat(suite.axis).isEqualTo(EvalAxis.EMBED)
    }

    @Test
    fun `an unknown suite names the shipped ones`() {
        assertThatThrownBy { EvalSuites.load("nope") }
            .hasMessageContaining("recall-core")
    }

    @Test
    fun `duplicate case ids and an out-of-range gate are rejected`() {
        val duplicates = """
            {"name":"dup","kind":"recall","gate":0.5,"cases":[
              {"type":"recall","id":"same","question":"a","uri":"/a.md"},
              {"type":"recall","id":"same","question":"b","uri":"/b.md"}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(duplicates, "dup").validate() }
            .hasMessageContaining("duplicate case ids")

        val badGate = """
            {"name":"bad","kind":"recall","gate":1.5,"cases":[
              {"type":"recall","id":"one","question":"a","uri":"/a.md"}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(badGate, "bad").validate() }
            .hasMessageContaining("gate must be within")
    }

    @Test
    fun `a case of another kind and a grounded case without needles are rejected`() {
        val mixed = """
            {"name":"mixed","kind":"extraction","gate":0.5,"cases":[
              {"type":"recall","id":"one","question":"a","uri":"/a.md"}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(mixed, "mixed").validate() }
            .hasMessageContaining("does not match the suite kind 'extraction'")

        val unverifiable = """
            {"name":"weak","kind":"grounded","gate":0.5,"cases":[
              {"type":"grounded","id":"one","question":"a","uri":"/a.md","needles":[]}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(unverifiable, "weak").validate() }
            .hasMessageContaining("needs at least one needle")
    }

    @Test
    fun `a grounded case cannot repeat its expected citation`() {
        val duplicate = """
            {"name":"dup-grounded","kind":"grounded","gate":0.9,"cases":[
              {"type":"grounded","id":"one","question":"a","uri":"/a.md","alternateUris":["/a.md"],"needles":["x"]}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(duplicate, "dup-grounded").validate() }
            .hasMessageContaining("repeats expected uris")
    }

    @Test
    fun `a malformed suite reports the source and never parses silently`() {
        assertThatThrownBy { EvalSuites.parse("""{"name":"x","kind":"recall"}""", "broken") }
            .hasMessageContaining("broken")
    }

    @Test
    fun `candidate gate range and duplicate expected uris are rejected`() {
        val badCandidate = """
            {"name":"bad","kind":"recall","gate":0.6,"candidateGate":1.5,"cases":[
              {"type":"recall","id":"one","question":"a","uri":"/a.md"}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(badCandidate, "bad").validate() }
            .hasMessageContaining("candidateGate must be within")

        val badAnswer = """
            {"name":"bad","kind":"recall","gate":0.6,"answerGate":-0.1,"cases":[
              {"type":"recall","id":"one","question":"a","uri":"/a.md"}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(badAnswer, "bad").validate() }
            .hasMessageContaining("answerGate must be within")

        val badEvidence = """
            {"name":"bad","kind":"recall","gate":0.6,"evidenceGate":1.1,"cases":[
              {"type":"recall","id":"one","question":"a","uri":"/a.md"}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(badEvidence, "bad").validate() }
            .hasMessageContaining("evidenceGate must be within")

        val duplicate = """
            {"name":"dup","kind":"recall","gate":0.6,"cases":[
              {"type":"recall","id":"one","question":"a","uri":"/a.md","alternateUris":["/a.md","/b.md"]}
            ]}
        """.trimIndent()
        assertThatThrownBy { EvalSuites.parse(duplicate, "dup").validate() }
            .hasMessageContaining("repeats expected uris")
    }
}
