#!/usr/bin/env nu
# Run the offline cross-encoder A/B over the exported dev-120 candidates:
# four input shapes, one report each. Dev selects the mechanism; the frozen
# holdouts are not read here and are not tuned against.
# aliases: strict

type DirPath = path
type FilePath = path
type Text = string
type Label = string
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
type Flags = list<string>

const PY: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/probe-rerank/.venv/bin/python"
const SCRIPT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/probe-rerank/ab-rerank.py"

def run-one [label: Label, extra: Flags]: nothing -> nothing {
    let out: FilePath = ($"($label).json" | path expand)
    let result: ShellRun = (
        ^$PY $SCRIPT
            --suite ../dev-120.json
            --candidates candidates
            --product-report ../runs/dev-relaxed-report.json
            --listwise-report ../runs/dev-rerank-relaxed-report.json
            --out $out
            ...$extra
            | complete
    )
    print $"=== ($label) exit=($result.exit_code) ==="
    print $result.stdout
    if not ($result.stderr | is-empty) { print ($result.stderr | str substring 0..500) }
}

def main [--workdir: DirPath]: nothing -> nothing {
    cd $workdir
    run-one "ab-ce-content-512" []
    run-one "ab-ce-content-600" ["--chars" "600"]
    run-one "ab-ce-title-600" ["--passage" "title" "--chars" "600"]
}
