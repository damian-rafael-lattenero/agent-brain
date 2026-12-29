#!/opt/homebrew/bin/nu
# Session-local forced reindex for the DocCard A/B. It runs in Ghostty so an
# app restart cannot kill the embedder work, and writes one completion receipt.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/reindex-document-cards-result.json"

type ReindexLeg = record<name: string, args: list<string>>
type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type ReindexResult = record<leg: string, exit_code: int, stdout: string, stderr: string>

def run-leg [leg: ReindexLeg]: nothing -> ReindexResult {
    let completed: CompletedProcess = (do { ^$BIN ...$leg.args } | complete)
    {leg: $leg.name, exit_code: $completed.exit_code, stdout: $completed.stdout, stderr: $completed.stderr}
}

def main []: nothing -> nothing {
    let legs: list<ReindexLeg> = [
        {name: "corpus", args: ["index", "--force"]}
        {name: "repos", args: ["index-repos", "--force"]}
    ]
    let results: list<ReindexResult> = ($legs | each {|leg| run-leg $leg })
    let failed: int = ($results | where {|result| $result.exit_code != 0 } | length)
    {completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), failed: $failed, legs: $results}
        | to json
        | save --force $RESULT
    print ($results | select leg exit_code | table)
    if $failed > 0 { exit 1 }
}
