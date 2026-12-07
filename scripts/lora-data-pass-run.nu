#!/opt/homebrew/bin/nu
# lora-data-pass-run.nu — the DATA-PASS unit (19/11): the lever is DATA, not
# epochs (2400 iters scored IDENTICAL to 400 — the failures were structural).
# 800 iters over the v2 dataset (the trivialPairs leg: short zero-reply turns
# labeled EMPTY, empties oversampled ×3), resuming from the checkpoint the
# 16:29 kill left at iter 400.
#
# MEASURED TRAP this script fixes (19/11 18:44 boot): a launchd RunAtLoad
# agent RE-FIRES on every boot. The retired com.zcode.lora-full retrained a
# COMPLETED run and clobbered the v2 split with the v1 export. So this script
# is IDEMPOTENT: a `done` marker makes a post-completion refire a no-op, and
# a boot DURING the run resumes from the latest checkpoint (save-every 400).
#
# One launchd shot: environment → dataset → training → serve → gate →
# ONE Telegram line with the verdict (loud on failure — the backup script's
# law: success is the log, failure is the alarm).
#
# MEASURED TRAP this script ALSO fixes (20/11, two forced restarts): the
# done marker was never written (the gate leg died before step 5), so the
# boot refires were NOT no-ops — the pass retrained at every boot (load
# average 272, the machine hung). Defense in depth: on completion AND on
# the no-op refire the script SELF-DISARMS launchd (see self-disarm).
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/lib/retry.nu retry-probe

export type LoraDir = string
export type VenvBinDir = string
export type ModelPath = string
export type DatasetPath = string
export type AdapterPath = string
export type WorkPath = string
export type GateOutPath = string
export type BinPath = string
export type Iters = int
export type Oversample = int
export type PlistDir = string
export type GraveyardPath = string
export type Labels = list<string>
export type Message = string
export type Uid = int
export type Step = list<string>
export type Steps = list<Step>
export type LandedStep = record<step: string, ok: bool>
export type LandedSteps = list<LandedStep>
export type MovedCount = int
export type LineText = string
export type Lines = list<LineText>
export type Closure = closure
export type ChatLine = string
export type ChatLines = list<ChatLine>
export type ResumePath = string
export type ArgList = list<string>
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type JobId = int
export type ReadyFlag = bool
export type Flag = bool
export type Flags = list<Flag>
export type ModelEntry = record<id: string>
export type ModelsAnswer = record<data: list<ModelEntry>>
export type ModelId = string
export type VerdictText = string
export type DataPassSplit = record<pairs: int, train: int, holdout: int, empties: int>

# boundary: dataset JSONL rows are untrusted; the assistant payload is parsed once and its sections are read.
export type DatasetRow = any

# boundary: the assistant JSON inside a dataset row is untrusted; facts/decisions/preferences/summary are read.
export type AssistantPayload = any

# boundary: the eval CLI's gate report is untrusted JSON; passed/total/ok/metrics/cases are read.
export type GateReport = any

export type ParsedPair = record<idx: int, row: DatasetRow>
export type ParsedPairs = list<ParsedPair>
export type PosRow = record<n: int, row: DatasetRow>
export type PosRows = list<PosRow>
export type Seat = int

# The v2 split law's classifier: an EMPTY extraction owns none of the four sections.
export def empty-payload? [payload: AssistantPayload]: nothing -> Flag {
    let parts: Flags = [
        ($payload.facts | is-empty)
        ($payload.decisions | is-empty)
        ($payload.preferences | is-empty)
        ($payload.summary | str trim | is-empty)
    ]
    ($parts | all {|b| $b })
}

# A POSITIVE extraction owns at least one of the four sections.
export def positive-payload? [payload: AssistantPayload]: nothing -> Flag {
    let parts: Flags = [
        (not ($payload.facts | is-empty))
        (not ($payload.decisions | is-empty))
        (not ($payload.preferences | is-empty))
        (not ($payload.summary | str trim | is-empty))
    ]
    ($parts | any {|b| $b })
}

# Every 10th POSITIVE (0-based seat 0, 10, 20…) is the hold-out.
export def holdout-seat [positiveIndex: Seat]: nothing -> Flag {
    $positiveIndex mod 10 == 0
}

const REPO: LoraDir = "/Users/lattenero/Projects/agent-brain"
const LORA: LoraDir = "/Users/lattenero/Projects/agent-brain/evals/lora"
const VENV_BIN: VenvBinDir = "/Users/lattenero/Projects/agent-brain/evals/lora/venv/bin"
const BASE_MODEL: ModelPath = "/Users/lattenero/Projects/agent-brain/evals/lora/base-model"
const DATASET: DatasetPath = "/Users/lattenero/Projects/agent-brain/evals/lora/lora-pairs-1795114572678.jsonl"
const ADAPTER: AdapterPath = "/Users/lattenero/Projects/agent-brain/evals/lora/adapter-data-pass"
const WORK: WorkPath = "/Users/lattenero/Projects/agent-brain/evals/lora/full-run"
const GATE_OUT: GateOutPath = "/Users/lattenero/Projects/agent-brain/evals/lora/data-pass-gate"
const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const ITERS: Iters = 800
const EMPTY_OVERSAMPLE: Oversample = 3
const LAUNCH_PLIST_DIR: PlistDir = "/Users/lattenero/Library/LaunchAgents"
const GRAVEYARD: GraveyardPath = "/Users/lattenero/Library/LaunchAgents/disabled-graveyard"
const LABELS: Labels = ["com.zcode.lora-data-pass", "com.zcode.lora-resume"]

def fail [msg: Message]: nothing -> nothing {
    print -e $"lora-data-pass: ($msg)"
    announce-loud $"🌙 <b>LoRA data-pass FAILED</b> — ($msg | str substring 0..250)"
    exit 1
}

# The self-disarm (20/11): the pass is TERMINAL once gated — launchd must
# never relaunch it. TRAP (launchd detachment law, measured 13/11): a script
# that boots out its OWN job dies mid-run with the whole tree, so this only
# DISABLES its own label (the override-DB flag survives reboots, the running
# job is untouched) and bootouts the OTHER agent (the KeepAlive resume job)
# from the side. The plists then move to the graveyard — no file left for
# any bootstrap to pick up; mv of the own plist is safe, only bootout kills.
# Best-effort and idempotent: a disarm landing twice is an honest no-op.
def self-disarm []: nothing -> nothing {
    let uid: Uid = (^id -u | into int)
    let steps: Steps = [
        ["bootout" $"gui/($uid)/com.zcode.lora-resume"]
        ["disable" $"gui/($uid)/com.zcode.lora-data-pass"]
        ["disable" $"gui/($uid)/com.zcode.lora-resume"]
    ]
    let landed: LandedSteps = ($steps | each {|step|
        let r: ShellRun = (try { do { ^launchctl ...$step } | complete } catch { {exit_code: 99, stdout: "", stderr: ""} })
        {step: ($step | str join ' '), ok: ($r.exit_code == 0)}
    })
    mkdir $GRAVEYARD
    let moved: MovedCount = ($LABELS
        | each {|l| $"($LAUNCH_PLIST_DIR)/($l).plist" }
        | where {|p| $p | path exists }
        | each {|p| try { mv -f $p $GRAVEYARD; true } catch { false } }
        | where {|ok| $ok == true }
        | length)
    let landedCount: MovedCount = ($landed | where ok | length)
    print $"disarm: launchctl ($landedCount)/($landed | length) landed · ($moved) plists to the graveyard"
}

# The v2 split law (19/11 data pass, deterministic): holdout = every 10th
# POSITIVE (0-based index); every EMPTY pair (the empty-extraction JSON —
# empty facts/decisions/preferences/summary — the negatives and the trivial
# leg alike) stays in train, oversampled ×3.
# 986 positives → 99 holdout → 887 + (89 × 3) = 1154 train / 99 holdout.
def prepare-data-pass []: nothing -> DataPassSplit {
    mkdir $WORK
    let lines: Lines = (open --raw $DATASET | lines | where {|l| ($l | str trim) != "" })
    let parsed: ParsedPairs = ($lines | enumerate | each {|it|
        {idx: $it.index, row: ($it.item | from json)}
    })
    let empties: ParsedPairs = ($parsed | where {|p| empty-payload? ($p.row.assistant | from json) })
    let pos: PosRows = ($parsed
        | where {|p| positive-payload? ($p.row.assistant | from json) }
        | enumerate | each {|it| {n: $it.index, row: $it.item.row}})
    let toChat: Closure = {|row|
        {messages: [
            {role: system, content: $row.system}
            {role: user, content: $row.user}
            {role: assistant, content: $row.assistant}
        ]} | to json -r
    }
    let holdout: ChatLines = ($pos | where {|p| holdout-seat $p.n } | get row | each $toChat)
    let train_pos: ChatLines = ($pos | where {|p| not (holdout-seat $p.n) } | get row | each $toChat)
    let train_empties: ChatLines = (seq 1 $EMPTY_OVERSAMPLE | each {|_| $empties | get row } | flatten | each $toChat)
    let train: ChatLines = ($train_pos ++ $train_empties)
    ($train | str join (char nl)) | save -f $"($WORK)/train.jsonl"
    ($holdout | str join (char nl)) | save -f $"($WORK)/valid.jsonl"
    open --raw $"($WORK)/valid.jsonl" | save -f $"($WORK)/test.jsonl"
    {pairs: ($lines | length), train: ($train | length), holdout: ($holdout | length), empties: ($empties | length)}
}

def main []: nothing -> nothing {
    # 0. the boot-refire guard: a launchd RunAtLoad agent re-fires on EVERY
    #    boot — after completion this is a silent no-op (the 19/11 trap),
    #    AND the refire re-disarms launchd (defense in depth: the plists may
    #    have crept back, the disable flag may have been lifted).
    if ($"($ADAPTER)/done" | path exists) {
        print "done marker present — boot refire, no-op"
        self-disarm
        exit 0
    }
    print $"== lora-data-pass (date now | format date '%Y-%m-%d %H:%M') =="

    # 1. the environment: venv and base model are persistent; rebuild what a
    #    reboot took (the venv is a symlink-free plain dir, mlx only).
    if not ($"($VENV_BIN)/mlx_lm.lora" | path exists) {
        fail $"venv missing at ($VENV_BIN)"
    }
    if not ($"($BASE_MODEL)/model.safetensors" | path exists) {
        fail $"base model missing at ($BASE_MODEL)"
    }

    # 2. the dataset (the v2 split law, deterministic — a boot mid-run
    #    rebuilds the EXACT same split before resuming).
    let data: DataPassSplit = (prepare-data-pass)
    print $"dataset: ($data.pairs) pairs — empties ×($EMPTY_OVERSAMPLE) — train ($data.train) / holdout ($data.holdout)"

    # 3. the recipe (same hyperparameters the killed run recorded in
    #    adapter_config.json). The dash-flags ride as LIST VALUES via spread
    #    — run-external with LITERAL --flags at the call site parses them as
    #    its own flags (measured: "unknown flag train").
    #    Resume: the newest checkpoint, if any — a boot mid-run re-enters
    #    here and continues from save-every's last save.
    let resume: ResumePath = (
        glob $"($ADAPTER)/0*_adapters.safetensors"
        | sort
        | if ($in | is-empty) { "" } else { $in | last }
    )
    print $"resume: (if $resume == "" { "fresh" } else { $resume })"
    let train_cmd: ArgList = ([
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
        "--adapter-path" $ADAPTER
    ] ++ (if $resume == "" { [] } else { ["--resume-adapter-file" $resume] }))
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
        "--adapter-path" $ADAPTER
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
        do { ^$BIN eval --suite extraction-core --out $GATE_OUT } | complete
    })
    job kill $srv
    if $gate.exit_code != 0 {
        fail $"the gate failed ($gate.exit_code): extraction-core ($gate.stderr | str substring 0..200)"
    }
    let report: GateReport = ($gate.stdout | from json)

    # 5. the idempotence marker: written ONLY after training+gate completed
    #    — a boot landing later sees it and never retrains. Then ONE honest
    #    line with the verdict vs the incumbents: deepseek 6/6, run-400 4/6.
    "ok" | save -f $"($ADAPTER)/done"
    let verdict: VerdictText = if ($report.ok) { "PASSED the gate" } else { "did NOT reach the gate" }
    announce $"🌙 LoRA data-pass · ($ITERS) iters (resume 400→800) · extraction-core ($report.passed)/($report.total) — ($verdict) vs deepseek 6/6 · p50 ($report.metrics.p50Ms) ms"
    print $"gate: ($report.passed)/($report.total) ok=($report.ok)"
    self-disarm
}
