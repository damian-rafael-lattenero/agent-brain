package dev.lattenero.brain.eval

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.math.log2

class EvalMetricsTest {
    @Test
    fun `percentiles are nearest-rank and total on empty input`() {
        assertThat(Percentiles.of(emptyList(), 50.0)).isZero()
        assertThat(Percentiles.of(listOf(7L), 95.0)).isEqualTo(7L)
        val samples = (1L..20L).toList()
        assertThat(Percentiles.of(samples, 0.0)).isEqualTo(1L)
        assertThat(Percentiles.of(samples, 50.0)).isEqualTo(10L)
        assertThat(Percentiles.of(samples, 95.0)).isEqualTo(19L)
        assertThat(Percentiles.of(samples, 100.0)).isEqualTo(20L)
    }

    @Test
    fun `percentiles do not depend on the order of the samples`() {
        val sorted = listOf(3L, 9L, 12L, 40L, 41L)
        val shuffled = listOf(41L, 3L, 40L, 12L, 9L)
        assertThat(Percentiles.of(shuffled, 50.0)).isEqualTo(Percentiles.of(sorted, 50.0))
        assertThat(Percentiles.of(shuffled, 95.0)).isEqualTo(Percentiles.of(sorted, 95.0))
        assertThat(Percentiles.of(shuffled, 50.0)).isLessThanOrEqualTo(Percentiles.of(shuffled, 95.0))
    }

    @Test
    fun `the declared price table makes local free and unknown unknown`() {
        val table = PriceTable.parse(
            """
            {"currency":"USD","entries":[
              {"provider":"ollama","model":"*","promptPer1m":0.0,"completionPer1m":0.0},
              {"provider":"glm","model":"*","promptPer1m":null,"completionPer1m":null}
            ]}
            """.trimIndent(),
        )
        assertThat(table.cost("ollama", "qwen2.5:3b", 1_000, 500)).isEqualTo(Cost(0.0, known = true))
        assertThat(table.cost("glm", "glm-4.5-flash", 1_000, 500)).isEqualTo(Cost(0.0, known = false))
        assertThat(table.cost("nobody", "nothing", 1, 1).known).isFalse()
    }

    @Test
    fun `an exact price wins over the provider wildcard`() {
        val table = PriceTable.parse(
            """
            {"entries":[
              {"provider":"glm","model":"*","promptPer1m":1.0,"completionPer1m":2.0},
              {"provider":"glm","model":"cheap","promptPer1m":0.5,"completionPer1m":0.5}
            ]}
            """.trimIndent(),
        )
        val cost = table.cost("glm", "cheap", 1_000_000, 1_000_000)
        assertThat(cost.known).isTrue()
        assertThat(cost.usd).isEqualTo(1.0)
        assertThat(table.cost("glm", "other", 1_000_000, 0).usd).isEqualTo(1.0)
    }

    @Test
    fun `the shipped table parses and declares local inference free`() {
        val table = PriceTable.load()
        assertThat(table.entries).isNotEmpty
        assertThat(table.cost("ollama", "qwen2.5:1.5b", 10_000, 10_000)).isEqualTo(Cost(0.0, known = true))
        assertThat(table.cost("ollama", "anything", 1, 1).known).isTrue()
    }

    @Test
    fun `token estimation is four characters per token, ceiling`() {
        assertThat(Tokens.estimate("")).isZero()
        assertThat(Tokens.estimate("abc")).isEqualTo(1L)
        assertThat(Tokens.estimate("abcd")).isEqualTo(1L)
        assertThat(Tokens.estimate("abcde")).isEqualTo(2L)
        assertThat(Tokens.estimate(listOf("abcd", "abc"))).isEqualTo(2L)
    }

    @Test
    fun `suite metrics aggregate latency, tokens and declared cost from the cases`() {
        val table = PriceTable.parse("""{"entries":[{"provider":"ollama","model":"*","promptPer1m":0.0,"completionPer1m":0.0}]}""")
        val cases = listOf(
            CaseResult(id = "a", ok = true, durationMs = 10, promptTokens = 100, completionTokens = 10),
            CaseResult(id = "b", ok = false, durationMs = 30, promptTokens = 50, completionTokens = 5),
            CaseResult(id = "c", ok = true, durationMs = 20),
        )
        val identity = ModelIdentity("qwen2.5:3b", "ollama", "nomic-embed-text")
        val metrics = SuiteMetricsCalculator.of(cases, EvalKind.EXTRACTION, table, identity, durationMs = 123)
        assertThat(metrics.p50Ms).isEqualTo(20)
        assertThat(metrics.p95Ms).isEqualTo(30)
        assertThat(metrics.promptTokens).isEqualTo(150)
        assertThat(metrics.completionTokens).isEqualTo(15)
        assertThat(metrics.costUsd).isZero()
        assertThat(metrics.costKnown).isTrue()
        assertThat(metrics.durationMs).isEqualTo(123)
        assertThat(metrics.supported).isNull()
        assertThat(metrics.supportChecked).isNull()
        assertThat(metrics.evidenceSupported).isNull()
        assertThat(metrics.evidenceChecked).isNull()
        assertThat(metrics.retrieval).isNull()
    }

    @Test
    fun `suite metrics count support only when the runner checked it`() {
        val cases = listOf(
            CaseResult(id = "a", ok = true, durationMs = 10, supported = true, supportedAtK = true),
            CaseResult(id = "b", ok = true, durationMs = 20, supported = false, supportedAtK = true),
            CaseResult(id = "c", ok = true, durationMs = 30, supported = null, supportedAtK = false),
        )
        val metrics = SuiteMetricsCalculator.of(cases, EvalKind.RECALL, PriceTable(), ModelIdentity("m", "ollama", "n"), 0)
        assertThat(metrics.supportChecked).isEqualTo(2)
        assertThat(metrics.supported).isEqualTo(1)
        assertThat(metrics.evidenceChecked).isEqualTo(3)
        assertThat(metrics.evidenceSupported).isEqualTo(2)
        assertThat(metrics.retrieval).isNotNull
    }

    @Test
    fun `abstention cases grade absence and stay out of the rank columns`() {
        val cases = listOf(
            CaseResult(id = "clean", ok = true, durationMs = 10, rank = null, abstained = true),
            CaseResult(id = "stale", ok = false, durationMs = 10, rank = 1, abstained = true),
            CaseResult(id = "normal", ok = true, durationMs = 10, rank = 2, abstained = null),
        )
        val metrics = SuiteMetricsCalculator.of(
            cases,
            EvalKind.MEMORY,
            PriceTable(),
            ModelIdentity("m", "ollama", "n"),
            0,
        )
        val retrieval = requireNotNull(metrics.retrieval) { "memory suites keep their rank columns" }
        assertThat(metrics.abstentionChecked).isEqualTo(2)
        assertThat(metrics.staleAnswers).isEqualTo(1)
        assertThat(retrieval.cases).isEqualTo(1)
        assertThat(retrieval.mrr).isEqualTo(0.5)
    }

    @Test
    fun `recall suites carry the graded retrieval summary, other kinds never do`() {
        val ranks = listOf<Int?>(1, 1, 3, null, 2)
        val cases = ranks.mapIndexed { index, rank ->
            CaseResult(id = "c$index", ok = rank != null, durationMs = 10, rank = rank)
        }
        val identity = ModelIdentity("m", "ollama", "n")
        val recall = SuiteMetricsCalculator.of(cases, EvalKind.RECALL, PriceTable(), identity, 0).retrieval
        assertThat(recall).isNotNull
        assertThat(recall!!.cases).isEqualTo(5)
        assertThat(recall.mrr).isEqualTo((1.0 + 1.0 + 1.0 / 3.0 + 0.0 + 1.0 / 2.0) / 5.0)
        assertThat(recall.recall1).isEqualTo(2.0 / 5.0)
        assertThat(recall.recall5).isEqualTo(4.0 / 5.0)
        assertThat(recall.ndcg5).isEqualTo(
            (1.0 + 1.0 + 1.0 / log2(4.0) + 0.0 + 1.0 / log2(3.0)) / 5.0,
        )
        // the same ranks under a non-recall kind stay absent — the columns belong to retrieval
        val extraction = SuiteMetricsCalculator.of(cases, EvalKind.EXTRACTION, PriceTable(), identity, 0).retrieval
        assertThat(extraction).isNull()
    }

    @Test
    fun `multi-uri and evidence candidate columns are counted separately`() {
        val cases = listOf(
            CaseResult(
                id = "canonical",
                ok = true,
                durationMs = 10,
                rank = 1,
                answerRank = 1,
                answerAtK = true,
                candidateRank = 1,
                evidenceCandidateRank = 1,
                supportedAtK = true,
            ),
            CaseResult(
                id = "alternate",
                ok = false,
                durationMs = 10,
                answerRank = 3,
                answerAtK = true,
                supportedAtK = false,
            ),
            CaseResult(
                id = "evidence",
                ok = false,
                durationMs = 10,
                answerRank = null,
                answerAtK = false,
                candidateRank = 12,
                evidenceCandidateRank = 8,
                supportedAtK = true,
            ),
            CaseResult(
                id = "no-needles",
                ok = true,
                durationMs = 10,
                rank = 5,
                answerRank = 5,
                answerAtK = true,
                candidateRank = 5,
            ),
        )
        val metrics = SuiteMetricsCalculator.of(
            cases,
            EvalKind.RECALL,
            PriceTable(),
            ModelIdentity("m", "ollama", "n"),
            0,
        )

        assertThat(metrics.answerChecked).isEqualTo(4)
        assertThat(metrics.answerSupportedAt5).isEqualTo(3)
        // The candidate product column grades evidence-bearing cases, like the
        // evidence gate; a needle-free case never enters its denominator.
        assertThat(metrics.candidateChecked).isEqualTo(3)
        assertThat(metrics.candidateTargetAt50).isEqualTo(3)
        assertThat(metrics.candidateEvidenceAt50).isEqualTo(2)
    }

    @Test
    fun `zero disables an optional gate even when its evidence is unmeasured`() {
        assertThat(gateOk(null, null, null)).isNull()
        assertThat(gateOk(0.0, null, null)).isTrue()
        assertThat(gateOk(0.0, 0, 0)).isTrue()
        assertThat(gateOk(0.5, null, null)).isFalse()
        assertThat(gateOk(0.8, 8, 10)).isTrue()
        assertThat(gateOk(0.8, 7, 10)).isFalse()
    }
}
