package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RetrievalTraceTest {
    private val expected = "/docs/expected.md"

    private fun hit(id: Long, uri: String, vectorRank: Int? = null, textRank: Int? = null) =
        Hit(ChunkId(id), DocId(1), uri, "t", "h", 1, "content", 0.0, vectorRank, textRank)

    @Test
    fun `traced hits keep the store leg ranks and their final rank`() {
        val traced = TracedHit.of(listOf(hit(7, expected, vectorRank = 3, textRank = 9), hit(8, "/docs/other.md")))
        assertThat(traced).containsExactly(
            TracedHit(7, expected, 1, vectorRank = 3, textRank = 9),
            TracedHit(8, "/docs/other.md", 2, vectorRank = null, textRank = null),
        )
    }

    @Test
    fun `best leg rank is the minimum across every leg`() {
        val trace = trace(
            legs = listOf(
                LegTrace(QueryExpansion.LegRole.ORIGINAL, "q", listOf(TracedHit(1, expected, 4))),
                LegTrace(QueryExpansion.LegRole.RESTATEMENT, "q2", listOf(TracedHit(2, expected, 2))),
                LegTrace(QueryExpansion.LegRole.SYNONYM, "q3", emptyList()),
            ),
        )
        assertThat(trace.bestLegRank(expected)).isEqualTo(2)
        assertThat(trace.bestLegRank("/docs/absent.md")).isNull()
    }

    @Test
    fun `fused and final ranks are separate stages`() {
        val trace = trace(
            fused = listOf(TracedHit(1, expected, 3)),
            final = emptyList(),
        )
        assertThat(trace.fusedRank(expected)).isEqualTo(3)
        assertThat(trace.finalRank(expected)).isNull()
    }

    @Test
    fun `a uri suffix never matches a foreign path by name alone`() {
        val trace = trace(legs = listOf(LegTrace(QueryExpansion.LegRole.ORIGINAL, "q", listOf(TracedHit(1, "/bad/expected.mdX", 1)))))
        assertThat(trace.bestLegRank(expected)).isNull()
    }

    private fun trace(
        legs: List<LegTrace> = emptyList(),
        fused: List<TracedHit> = emptyList(),
        final: List<TracedHit> = emptyList(),
    ) = RetrievalTrace(
        legs = legs,
        fused = fused,
        rerankRequested = false,
        reranked = false,
        final = final,
    )
}
