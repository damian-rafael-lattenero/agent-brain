#!/opt/homebrew/bin/nu
# lora-full-run.nu — the overnight FULL recipe (unit 4's second half, the
# owner's word 18/11): 2-3 epochs over the self-distilled pairs, the two
# gate failures (trivial-turn emptiness, content needle) being its homework.
# One launchd shot: environment → dataset → training → serve → gate → ledger
# → ONE Telegram line with the verdict (loud on failure — the backup script's
# law: success is the log, failure is the alarm).
#
# Recipe deltas vs run 400 (docs/lora-run-400.md):
#   - iters 2400 ≈ 2.7 epochs over 892 train pairs (~10 h at the measured
#     ~15 s/iter, ollama sharing the GPU);
#   - the 31 negatives ride at their NATURAL ratio (3% of pairs) — mlx has no
#     per-example loss weight, so the plan's 0.1-0.2 weight is approximated by
#     the ratio itself;
#   - fresh run: the iter-400 adapter stays archived in evals/lora/adapter-400
#     and the verdicts compare against deepseek 6/6 with the same gate.
#
# Everything this script needs survives reboots: the venv, the base model and
# the dataset live under evals/lora/ (gitignored — private transcripts).
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/lib/retry.nu retry-probe

export type RepoDir = string
export type LoraDir = string
export type VenvBinDir = string
export type ModelPath = string
export type DatasetPath = string
export type WorkPath = string
export type BinPath = string
export type Iters = int
export type Count = int
export type HoldoutFraction = float
export type Message = string
export type LineText = string
export type Lines = list<LineText>
export type ChatLine = string
export type ChatLines = list<ChatLine>
export type HoldoutCount = int
export type CutCount = int
export type ArgList = list<string>
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type JobId = int
export type ReadyFlag = bool
export type ModelEntry = record<id: string>
export type ModelsAnswer = record<data: list<ModelEntry>>
export type ModelId = string
export type VerdictText = string
export type DataSplit = record<pairs: int, train: int, holdout: int>

# boundary: dataset JSONL rows are untrusted; system/user/assistant are read and rewrapped once.
export type DatasetRow = any

# boundary: the eval CLI's gate report is untrusted JSON; passed/total/ok/metrics are read.
export type GateReport = any

const REPO: RepoDir = "/Users/lattenero/Projects/agent-brain"
const LORA: LoraDir = "/Users/lattenero/Projects/agent-brain/evals/lora"
const VENV_BIN: VenvBinDir = "/Users/lattenero/Projects/agent-brain/evals/lora/venv/bin"
const BASE_MODEL: ModelPath = "/Users/lattenero/Projects/agent-brain/evals/lora/base-model"
const DATASET: DatasetPath = "/Users/lattenero/Projects/agent-brain/evals/lora/lora-pairs-1795035398463.jsonl"
const WORK: WorkPath = "/Users/lattenero/Projects/agent-brain/evals/lora/full-run"
const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const ITERS: Iters = 2400
const HOLDOUT_FRACTION: HoldoutFraction = 0.1

def fail [msg: Message]: nothing -> nothing {
    print -e $"lora-full: ($msg)"
    announce-loud $"🌙 <b>LoRA full run FAILED</b> — ($msg | str substring 0..250)"
    exit 1
}

# The time-ordered split: the LAST hold-out fraction is valid/test (future
# turns, never memorized), at least one pair when the set is small, the rest
# is train. Pure: the counts, no file touched.
export def split-counts [pairs: Count, fraction: HoldoutFraction]: nothing -> DataSplit {
    let floored: HoldoutCount = ($pairs * $fraction | math floor)
    let holdout: HoldoutCount = (if $floored < 1 { 1 } else { $floored })
    {pairs: $pairs, train: ($pairs - $holdout), holdout: $holdout}
}

# The dataset's flat system/user/assistant row rewrapped into the chat
# messages format MLX trains on.
export def chat-line [row: DatasetRow]: nothing -> ChatLine {
    {messages: [
        {role: system, content: $row.system}
        {role: user, content: $row.user}
        {role: assistant, content: $row.assistant}
    ]} | to json -r
}

# The dataset of record (flat system/user/assistant) rewrapped into the chat
# messages format MLX trains on, then split time-ordered: the LAST hold-out
# fraction is valid/test (future turns, never memorized), the rest is train.
def prepare-data []: nothing -> DataSplit {
    mkdir $WORK
    let lines: Lines = (open --raw $DATASET | lines | where {|l| ($l | str trim) != "" })
    let chat: ChatLines = ($lines | each {|line| chat-line ($line | from json) })
    let split: DataSplit = (split-counts ($chat | length) $HOLDOUT_FRACTION)
    ($chat | first $split.train | str join (char nl)) | save -f $"($WORK)/train.jsonl"
    ($chat | skip $split.train | str join (char nl)) | save -f $"($WORK)/valid.jsonl"
    open --raw $"($WORK)/valid.jsonl" | save -f $"($WORK)/test.jsonl"
    $split
}

def main []: nothing -> nothing {
    print $"== lora-full-run (date now | format date '%Y-%m-%d %H:%M') =="

    # 1. the environment: venv and base model are persistent; rebuild what a
    #    reboot took (the venv is a symlink-free plain dir, mlx only).
    if not ($"($VENV_BIN)/mlx_lm.lora" | path exists) {
        fail $"venv missing at ($VENV_BIN)"
    }
    if not ($"($BASE_MODEL)/model.safetensors" | path exists) {
        fail $"base model missing at ($BASE_MODEL)"
    }

    # 2. the dataset (deterministic split, the plan's hold-out law).
    let data: DataSplit = (prepare-data)
    print $"dataset: ($data.pairs) pairs — train ($data.train) / holdout ($data.holdout)"

    # 3. the full recipe. A non-zero exit here is the failure path: loud.
    #    The probe pattern (build.nu): the dash-flags ride as LIST VALUES via
    #    spread — run-external with LITERAL --flags at the call site parses
    #    them as its own flags (measured: "unknown flag train").
    let train_cmd: ArgList = [
        $"($VENV_BIN)/mlx_lm.lora"
        "--train"
        "--model" $BASE_MODEL
        "--data" $WORK
        "--fine-tune-type" "lora"
        "--batch-size" "1"
        "--iters" ($ITERS | into string)
        "--learning-rate" "1e-4"
        "--num-layers" "16"
        "--mask-prompt"
        "--max-seq-length" "1536"
        "--steps-per-eval" "400"
        "--steps-per-report" "200"
        "--save-every" "400"
        "--adapter-path" $"($LORA)/adapter-full"
    ]
    let train: ShellRun = (do { run-external $train_cmd.0 ...($train_cmd | skip 1) } | complete)
    if $train.exit_code != 0 {
        fail $"training exited ($train.exit_code): ($train.stderr | str substring 0..200)"
    }
    print $"training done: ($ITERS) iters"

    # 4. the gate: serve the fresh adapter, read the server's OWN model id,
    #    run extraction-core with env-only overrides, stop the server.
    let serve_cmd: ArgList = [
        $"($VENV_BIN)/mlx_lm.server"
        "--model" $BASE_MODEL
        "--adapter-path" $"($LORA)/adapter-full"
        "--port" "8769"
    ]
    let srv: JobId = (job spawn { run-external $serve_cmd.0 ...($serve_cmd | skip 1) })
    # The server has no file event to announce readiness: RETRY arm, 150 s.
    let ready: ReadyFlag = (retry-probe 150 {||
        let probe: ShellRun = (do { curl -s http://127.0.0.1:8769/v1/models } | complete)
        $probe.exit_code == 0
    })
    if not $ready {
        job kill $srv
        fail "the mlx server never became ready"
    }
    let served: ModelsAnswer = (curl -s http://127.0.0.1:8769/v1/models | from json)
    let model_id: ModelId = ($served.data | first | get id)
    let gate: ShellRun = (with-env {
        AB_CHAT_PROVIDER: openai
        AB_CHAT_BASE_URL: "http://127.0.0.1:8769/v1"
        AB_CHAT_MODEL: $model_id
        OPENAI_API_KEY: dummy
    } {
        do { ^$BIN eval --suite extraction-core --out $"($LORA)/full-run" } | complete
    })
    job kill $srv
    if $gate.exit_code != 0 {
        fail $"the gate failed ($gate.exit_code): extraction-core ($gate.stderr | str substring 0..200)"
    }
    let report: GateReport = ($gate.stdout | from json)

    # 5. ONE honest line with the verdict: the incumbent is deepseek 6/6.
    let verdict: VerdictText = if ($report.ok) { "PASSED the gate" } else { "did NOT reach the gate" }
    announce $"🌙 LoRA full · ($ITERS) iters · extraction-core ($report.passed)/($report.total) — ($verdict) vs deepseek 6/6 · p50 ($report.metrics.p50Ms) ms"
    print $"gate: ($report.passed)/($report.total) ok=($report.ok)"
}
