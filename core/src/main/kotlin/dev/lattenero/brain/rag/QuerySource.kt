package dev.lattenero.brain.rag

/**
 * WHERE a logged query came from — the honest usage log's axis. The nightly
 * usage eval must measure REAL callers, but the boundary also serves the
 * healthcheck's fixed probe (a literal, fired on every `fleet healthcheck`)
 * and the fleet battery's corpus leg: without a source those repeats ate half
 * the nightly sample (measured 29–30/11: one probe literal was 10–11 of the
 * 20 graded cases, two nights running).
 *
 * The wire word rides the `X-Brain-Source` request header. A caller that
 * sends nothing IS a real caller: [Agent] is the honest default, and [parse]
 * is TOTAL — an unknown word degrades to [Agent], never to an excluded
 * source, so a typo in a caller can never hide its traffic from the eval.
 * Probe and eval rows still land in the log (evidence, the runbook reads
 * them) but they insert PRE-GRADED with a marker verdict: they never enter
 * the grading queue, and the doctor's denominator stays real calls.
 */
sealed interface QuerySource {
    /** The lowercase word the `X-Brain-Source` header carries. */
    val wire: String

    /** The healthcheck's probe: evidence for the runbook, never a usage case. */
    data object Probe : QuerySource {
        override val wire: String = "probe"
    }

    /** The fleet battery's corpus leg: its questions have ground truth in the script. */
    data object Eval : QuerySource {
        override val wire: String = "eval"
    }

    /** Every real caller — the default for a missing or unknown header word. */
    data object Agent : QuerySource {
        override val wire: String = "agent"
    }

    companion object {
        val entries: List<QuerySource> = listOf(Probe, Eval, Agent)

        /** TOTAL: null or an unknown word is [Agent] — unlabelled traffic is real traffic. */
        fun parse(header: String?): QuerySource = when (header?.trim()?.lowercase()) {
            Probe.wire -> Probe
            Eval.wire -> Eval
            else -> Agent
        }
    }
}
