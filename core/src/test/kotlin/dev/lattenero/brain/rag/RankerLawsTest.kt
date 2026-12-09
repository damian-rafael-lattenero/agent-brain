package dev.lattenero.brain.rag

import dev.lattenero.brain.eval.CaseResult
import dev.lattenero.brain.eval.EvalAxis
import dev.lattenero.brain.eval.EvalKind
import dev.lattenero.brain.eval.EvalReport
import dev.lattenero.brain.eval.ModelIdentity
import dev.lattenero.brain.eval.PriceTable
import dev.lattenero.brain.eval.SuiteMetricsCalculator
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RankerLawsTest {

    @Test
    fun `features are normalized inverse ranks and bounded overlap`() {
        val features = RankerFeatureExtractor.of(
            query = "where is `job spawn`?",
            uri = "commands/docs/job_spawn.md",
            fusedRank = 1,
            legRank = 2,
            vectorRank = 1,
            textRank = 3,
        )
        assertThat(features.fused).isEqualTo(0.5)
        assertThat(features.leg).isEqualTo(1.0 / 3.0)
        assertThat(features.vector).isEqualTo(0.5)
        assertThat(features.text).isEqualTo(0.25)
        assertThat(features.uriTerms).isEqualTo(1.0)
        assertThat(features.exact).isEqualTo(1.0)
    }

    @Test
    fun `a model round-trips and rejects a different feature order`() {
        val model = model(listOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertThat(ListwiseRanker.parse(Json.encodeToString(RankerModel.serializer(), model)))
            .isEqualTo(RankerLoad.Loaded(model))
        val wrongOrder = model.copy(receipt = model.receipt.copy(featureNames = listOf("fused")))
        val rejected = ListwiseRanker.parse(Json.encodeToString(RankerModel.serializer(), wrongOrder)).fold(
            loaded = { false },
            rejected = { true },
        )
        assertThat(rejected).isTrue()
    }

    @Test
    fun `the learned winner prefers the fused-first candidate on a reversed list`() {
        val first = hit(1, "docs/first.md")
        val second = hit(2, "docs/second.md")
        val model = model(listOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertThat(
            ListwiseRanker.choose(
                model,
                "first candidate",
                ordered = listOf(second, first),
                fused = listOf(first, second),
            ),
        ).isEqualTo(first)
    }

    @Test
    fun `URI split never leaks one document into both partitions`(): Unit = runBlocking {
        checkAll(50, Arb.list(Arb.int(0..500), 5..50)) { ids ->
            val pairs = ids.map { id ->
                RankingPair("doc-$id", features(1.0), features(0.0))
            }
            val split = PairwiseTrainer.split(pairs)
            val trainUris = split.training.map { it.groupUri }.toSet()
            val validationUris = split.validation.map { it.groupUri }.toSet()
            assertThat(trainUris.intersect(validationUris)).isEmpty()
            assertThat(split.training + split.validation).hasSameSizeAs(pairs)
        }
    }

    @Test
    fun `pairwise training separates a clean signal without losing reproducibility`() {
        val pairs = (0 until 100).map { index ->
            RankingPair("doc-$index", features(0.9), features(0.1))
        }
        val first = PairwiseTrainer.train(pairs, listOf("synthetic"))
        val second = PairwiseTrainer.train(pairs, listOf("synthetic"))
        assertThat(first).isEqualTo(second)
        assertThat(first.receipt.validationGroups).isGreaterThan(0)
        assertThat(first.receipt.validationAccuracy).isGreaterThan(0.9)
        assertThat(first.weights.first()).isGreaterThan(0.0)
        assertThat(ListwiseRanker.parse(Json.encodeToString(RankerModel.serializer(), first)))
            .isEqualTo(RankerLoad.Loaded(first))
    }

    @Test
    fun `spent reports yield one pair per miss and skip a correct winner`() {
        val miss = CaseResult(
            id = "miss",
            ok = false,
            durationMs = 1,
            question = "where is alpha?",
            expectedUri = "a.md",
            topUri = "b.md",
            trace = trace(
                listOf(
                    TracedHit(2, "b.md", 1),
                    TracedHit(1, "a.md", 2),
                ),
            ),
        )
        val correct = miss.copy(id = "correct", topUri = "a.md", trace = trace(listOf(TracedHit(1, "a.md", 1))))
        val dataset = RankerDatasetReader.fromParsed(listOf(report(listOf(miss, correct))), listOf("spent.json"))
        assertThat(dataset.pairs).singleElement().satisfies { pair ->
            assertThat(pair.groupUri).isEqualTo("a.md")
            assertThat(pair.positive.fused).isEqualTo(1.0 / 3.0)
            assertThat(pair.negative.fused).isEqualTo(0.5)
        }
    }

    private fun model(weights: List<Double>): RankerModel = RankerModel(
        version = "test",
        weights = weights,
        receipt = RankerReceipt(
            featureNames = RankerFeatures.NAMES,
            trainingGroups = 1,
            validationGroups = 1,
            validationAccuracy = 1.0,
            epochs = PairwiseTrainer.EPOCHS,
            learningRate = PairwiseTrainer.LEARNING_RATE,
            l2 = PairwiseTrainer.L2,
            sourceReports = listOf("test.json"),
        ),
    )

    private fun features(fused: Double): RankerFeatures = RankerFeatures(fused, 0.0, 0.0, 0.0, 0.0, 0.0)

    private fun hit(id: Long, uri: String): Hit =
        Hit(ChunkId(id), DocId(id), uri, "t", "h", 0, "content", 0.0, null, null)

    private fun trace(fused: List<TracedHit>): RetrievalTrace = RetrievalTrace(
        legs = listOf(LegTrace(QueryExpansion.LegRole.ORIGINAL, "where is alpha?", fused)),
        fused = fused,
        rerankRequested = true,
        reranked = true,
        final = fused,
    )

    private fun report(cases: List<CaseResult>): EvalReport {
        val identity = ModelIdentity("m", "opencode", "embed")
        return EvalReport(
            runId = "run",
            suite = "spent",
            kind = EvalKind.RECALL,
            axis = EvalAxis.EMBED,
            model = identity.model,
            provider = identity.provider,
            embedModel = identity.embedModel,
            gate = 0.0,
            passed = cases.count { it.ok },
            total = cases.size,
            ok = true,
            metrics = SuiteMetricsCalculator.of(cases, EvalKind.RECALL, PriceTable(), identity, 0),
            cases = cases,
            startedAt = "2026-12-09T00:00:00Z",
            durationMs = 0,
        )
    }
}
