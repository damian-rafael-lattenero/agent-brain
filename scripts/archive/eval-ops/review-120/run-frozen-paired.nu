#!/Users/lattenero/.local/bin/nu-nightly
# long: run the untouched verifier on baseline and variant over one proven corpus.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type Corpus = record<documents: int, chunks: int, maxChunk: int, lastIndex: string, fingerprint: string>
type Moment = string
type ArmLabel = string
type BinPath = path
type FilePath = path
type Query = string
type Sha = string
type Fingerprint = string
type ExitCode = int
type Body = string
type EvalCompletion = record<ok: bool, total: int>
type Flag = bool

const SUITE: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-fresh-200-v2.json"
const EXPECTED_SHA: Sha = "9c75337b22c0a8403148170a1ba56de9d2cd5447a75a6862e1fd22f2d71e9218"
const EXPECTED_CORPUS: Fingerprint = "0d5cc5e1f71765b989434a9b4bcb6dda"
const RUN_ARM: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-stage-eval.nu"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const BASELINE: BinPath = "/private/tmp/brain-kap510-base/core/build/install/agent-brain/bin/agent-brain"
const VARIANT: BinPath = "/Users/lattenero/Projects/.worktrees/agent-brain-rag-selection-membership/core/build/install/agent-brain/bin/agent-brain"
const RECEIPT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/fresh-v2-paired-receipt.json"
const CORPUS_SQL: Query = "select json_build_object('documents', (select count(*) from documents), 'chunks', (select count(*) from chunks), 'maxChunk', (select max(id) from chunks), 'lastIndex', (select max(updated_at) from documents), 'fingerprint', md5((select count(*) from documents)::text || ':' || (select count(*) from chunks)::text || ':' || (select max(id) from chunks)::text || ':' || (select max(updated_at) from documents)::text));"

def corpus [moment: Moment]: nothing -> Corpus {
    log-step $"frozen paired: corpus receipt ($moment)"
    ^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $CORPUS_SQL | str trim | from json
}

def validate-arm [label: ArmLabel, report: FilePath, done: FilePath]: nothing -> nothing {
    let evalCode: ExitCode = (open --raw $done | str trim | into int)
    let completion: EvalCompletion = (open --raw $report | from json)
    if $completion.total != 200 or not $completion.ok {
        error make {msg: $"($label) report is incomplete or failed its canonical gate"}
    }
    let legacyGateExit: Flag = $label == "fresh-v2-baseline" and $evalCode == 1
    if $evalCode != 0 and not $legacyGateExit {
        error make {msg: $"($label) eval failed with exit ($evalCode); paired run stopped"}
    }
    if $legacyGateExit {
        log-step "frozen paired: baseline exit 1 was the pre-fix disabled empty optional gates"
    }
}

def run-arm [label: ArmLabel, bin: BinPath]: nothing -> nothing {
    let report: FilePath = ($OUTDIR | path join $"($label)-report.json")
    let done: FilePath = ($OUTDIR | path join $"($label).done")
    if ($report | path exists) and ($done | path exists) {
        log-step $"frozen paired: reusing completed ($label); no cases rerun"
        validate-arm $label $report $done
        return
    }
    log-step $"frozen paired: ($label) starts"
    ^nu $RUN_ARM --suite $SUITE --label $label --outdir $OUTDIR --stage listwise --bin $bin
    let processCode: ExitCode = $env.LAST_EXIT_CODE
    if $processCode != 0 {
        error make {msg: $"($label) wrapper failed with exit ($processCode)"}
    }
    validate-arm $label $report $done
    log-step $"frozen paired: ($label) completed"
}

def main []: nothing -> nothing {
    if ($RECEIPT | path exists) {
        error make {msg: $"paired receipt already exists: ($RECEIPT)"}
    }
    let actualSha: Sha = (^shasum -a 256 $SUITE | split row ' ' | first)
    if $actualSha != $EXPECTED_SHA {
        error make {msg: $"frozen suite hash changed: ($actualSha)"}
    }
    log-step $"frozen paired: suite sha256 ($actualSha), baseline 6c4be0d, variant 1e28967"
    let before: Corpus = (corpus "paired start or resume")
    if $before.fingerprint != $EXPECTED_CORPUS {
        error make {msg: $"corpus differs from the paired baseline fingerprint: ($before.fingerprint)"}
    }
    run-arm "fresh-v2-baseline" $BASELINE
    let middle: Corpus = (corpus "between arms")
    if $middle.fingerprint != $before.fingerprint {
        error make {msg: "corpus changed during baseline; variant not started and comparison invalid"}
    }
    run-arm "fresh-v2-listwise-20" $VARIANT
    let after: Corpus = (corpus "after variant")
    if $after.fingerprint != $before.fingerprint {
        error make {msg: "corpus changed during variant; comparison invalid"}
    }
    let body: Body = ({
        suite: $SUITE
        suiteSha256: $actualSha
        baselineCommit: "6c4be0d"
        variantCommit: "1e28967"
        before: $before
        between: $middle
        after: $after
    } | to json)
    log-step $"frozen paired: writing provenance receipt ($RECEIPT)"
    $body | save $RECEIPT
    print "frozen paired comparison complete; corpus fingerprint unchanged"
}
