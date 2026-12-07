#!/opt/homebrew/bin/nu
# lora-gate.nu — the data-pass adapter's final gate: serve the adapter on a
# local OpenAI-compatible endpoint, probe ready, run extraction-core against
# it with env-only overrides (production config untouched), print the report.
# The report rides the ledger as its own run row — the referee is the eval.
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce]
use /Users/lattenero/Scripts/lib/retry.nu retry-probe

export type VenvDir = string
export type ModelPath = string
export type AdapterPath = string
export type BinPath = string
export type OutDir = string
export type ArgList = list<string>
export type JobId = int
export type ReadyFlag = bool
export type ModelId = string
export type ModelEntry = record<id: string>
export type ModelsAnswer = record<data: list<ModelEntry>>
export type VerdictText = string
export type DetailText = string
export type Count = int
export type CaseLine = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>

# boundary: the eval CLI's report is untrusted JSON; passed/total/gate/ok/metrics/cases are read.
export type EvalReport = any

# boundary: one eval case is untrusted JSON; id, ok and failure are read.
export type CaseRow = any

const VENV: VenvDir = "/Users/lattenero/Projects/agent-brain/evals/lora/venv/bin"
const BASE: ModelPath = "/Users/lattenero/Projects/agent-brain/evals/lora/base-model"
const ADAPTER: AdapterPath = "/Users/lattenero/Projects/agent-brain/evals/lora/adapter-data-pass"
const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const OUT: OutDir = "/Users/lattenero/Projects/agent-brain/evals/lora"

# The seat's verdict: only a 6/6 matches the incumbent.
export def gate-verdict [passed: Count]: nothing -> VerdictText {
    if $passed == 6 { "6/6 — MATCHES the incumbent" } else { "less than deepseek 6/6 — the seat does not move" }
}

# One case's line: the failure text, or "-" when the case passed.
export def case-line [case: CaseRow]: nothing -> CaseLine {
    $"($case.id): ok=($case.ok) fail=($case.failure | default '-')"
}

def main []: nothing -> nothing {
    # run-external rejects literal --flags: they ride as quoted list values
    # via spread (KB: run-external-flag-traps).
    let serve_cmd: ArgList = [
        $"($VENV)/mlx_lm.server"
        "--model" $BASE
        "--adapter-path" $ADAPTER
        "--port" "8769"
    ]
    let srv: JobId = (job spawn { run-external $serve_cmd.0 ...($serve_cmd | skip 1) })
    # The readiness signal is the HTTP answer; it cannot push, so this is the
    # RETRY arm: each failed probe is the event, the backoff only spaces tries.
    let ready: ReadyFlag = (retry-probe 150 {||
        let probe: ShellRun = (do { curl -s http://127.0.0.1:8769/v1/models } | complete)
        $probe.exit_code == 0
    })
    if not $ready {
        print -e "gate: the mlx server never became ready"
        job kill $srv
        exit 1
    }
    let served: ModelsAnswer = (curl -s http://127.0.0.1:8769/v1/models | from json)
    let model_id: ModelId = ($served.data | first | get id)
    print $"served-model=($model_id)"
    let out: ShellRun = (with-env {
        AB_CHAT_PROVIDER: openai
        AB_CHAT_BASE_URL: "http://127.0.0.1:8769/v1"
        AB_CHAT_MODEL: $model_id
        OPENAI_API_KEY: dummy
    } {
        do { ^$BIN eval --suite extraction-core --out $OUT } | complete
    })
    job kill $srv
    print $"gate-exit=($out.exit_code)"
    let parsed: EvalReport = ($out.stdout | from json)
    print $"PASSED ($parsed.passed)/($parsed.total) gate ($parsed.gate) ok=($parsed.ok) p50=($parsed.metrics.p50Ms) ms"
    print ($parsed.cases | each {|c| case-line $c } | str join (char nl))
    let verdict: VerdictText = (gate-verdict $parsed.passed)
    announce $"🎓 LoRA data-pass final: ($parsed.passed)/($parsed.total) — ($verdict)"
}
