#!/Users/lattenero/.local/bin/nu-nightly
# long: build and compare the combined candidate against baseline on dev-120.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type Corpus = record<documents: int, chunks: int, maxChunk: int, lastIndex: string, fingerprint: string>
type Moment = string
type ArmLabel = string
type BinPath = path
type FilePath = path
type Query = string
type Fingerprint = string
type ExitCode = int
type Body = string
type EvalCompletion = record<ok: bool, total: int>
type Flag = bool

const SUITE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/dev-120.json"
const EXPECTED_CORPUS: Fingerprint = "ecb2b4333fc065db17ab0a31380a5604"
const RUN_ARM: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-stage-eval.nu"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const BASELINE: BinPath = "/private/tmp/brain-kap510-base/core/build/install/agent-brain/bin/agent-brain"
const VARIANT: BinPath = "/Users/lattenero/Projects/.worktrees/agent-brain-rag-combined-ltr/core/build/install/agent-brain/bin/agent-brain"
const RECEIPT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/dev-combined-paired-receipt.json"
const CORPUS_SQL: Query = "select json_build_object('documents', (select count(*) from documents), 'chunks', (select count(*) from chunks), 'maxChunk', (select max(id) from chunks), 'lastIndex', (select max(updated_at) from documents), 'fingerprint', md5((select count(*) from documents)::text || ':' || (select count(*) from chunks)::text || ':' || (select max(id) from chunks)::text || ':' || (select max(updated_at) from documents)::text));"

def corpus [moment: Moment]: nothing -> Corpus {
    log-step $"combined dev: corpus receipt ($moment)"
    ^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $CORPUS_SQL | str trim | from json
}

def validate-arm [label: ArmLabel, report: FilePath, done: FilePath]: nothing -> nothing {
    let evalCode: ExitCode = (open --raw $done | str trim | into int)
    let completion: EvalCompletion = (open --raw $report | from json)
    if $completion.total != 120 or not $completion.ok {
        error make {msg: $"($label) report is incomplete or failed its canonical gate"}
    }
    let legacyGateExit: Flag = $label == "dev-combined-baseline" and $evalCode == 1
    if $evalCode != 0 and not $legacyGateExit {
        error make {msg: $"($label) eval failed with exit ($evalCode); paired run stopped"}
    }
}

def run-arm [label: ArmLabel, bin: BinPath]: nothing -> nothing {
    let report: FilePath = ($OUTDIR | path join $"($label)-report.json")
    let done: FilePath = ($OUTDIR | path join $"($label).done")
    if ($report | path exists) and ($done | path exists) {
        log-step $"combined dev: reusing completed ($label); no cases rerun"
        validate-arm $label $report $done
        return
    }
    log-step $"combined dev: ($label) starts"
    ^nu $RUN_ARM --suite $SUITE --label $label --outdir $OUTDIR --stage listwise --bin $bin
    let processCode: ExitCode = $env.LAST_EXIT_CODE
    if $processCode != 0 {
        error make {msg: $"($label) wrapper failed with exit ($processCode)"}
    }
    validate-arm $label $report $done
}

def main []: nothing -> nothing {
    if ($RECEIPT | path exists) {
        error make {msg: $"combined dev receipt already exists: ($RECEIPT)"}
    }
    let before: Corpus = (corpus "paired start")
    if $before.fingerprint != $EXPECTED_CORPUS {
        error make {msg: $"corpus differs from the frozen combined fingerprint: ($before.fingerprint)"}
    }
    run-arm "dev-combined-baseline" $BASELINE
    let middle: Corpus = (corpus "between arms")
    if $middle.fingerprint != $before.fingerprint {
        error make {msg: "corpus changed during baseline; combined arm not started"}
    }
    run-arm "dev-combined-candidate" $VARIANT
    let after: Corpus = (corpus "after candidate")
    if $after.fingerprint != $before.fingerprint {
        error make {msg: "corpus changed during candidate; comparison invalid"}
    }
    let body: Body = ({
        suite: $SUITE
        baseline: "6c4be0d"
        candidate: "09b1645"
        before: $before
        between: $middle
        after: $after
    } | to json)
    log-step $"combined dev: writing provenance receipt ($RECEIPT)"
    $body | save $RECEIPT
    print "combined dev comparison complete; corpus fingerprint unchanged"
}
