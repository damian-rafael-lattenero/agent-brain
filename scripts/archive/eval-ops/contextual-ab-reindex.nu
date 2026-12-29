#!/opt/homebrew/bin/nu
# Isolated contextual A/B index. The production database is never touched.
# Contexts persist with each document, so rerunning an interrupted leg reuses
# what was already generated instead of spending the chat calls again.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/contextual-ab-result.json"
const PG_URL: string = "jdbc:postgresql://127.0.0.1:5433/agent_brain_context_ab"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type IndexLeg = record<name: string, args: list<string>>
type LegResult = record<leg: string, exit_code: int, stdout: string, stderr: string>

def run-leg [leg: IndexLeg]: nothing -> LegResult {
    let completed: CompletedProcess = (do { ^$BIN ...$leg.args } | complete)
    let report: record = try {
        $completed.stdout | from json
    } catch {
        {documents: -1, indexed: -1, failed: [-1], contextsGenerated: -1, contextFallbacks: -1, contextsReused: -1}
    }
    print $"($leg.name): exit ($completed.exit_code) · docs ($report.documents) · generated ($report.contextsGenerated) · fallback ($report.contextFallbacks) · reused ($report.contextsReused)"
    {leg: $leg.name, exit_code: $completed.exit_code, stdout: $completed.stdout, stderr: $completed.stderr}
}

def main []: nothing -> nothing {
    $env.AB_PG_URL = $PG_URL
    $env.AB_RAG_CONTEXT = "true"
    $env.AB_RAG_CONTEXT_MODEL = "qwen2.5:3b"
    $env.AB_MEMORY_WORKER = "false"
    let legs: list<IndexLeg> = [
        {name: "corpus", args: ["index", "--force"]}
        {name: "kap", args: ["index-repos", "--force", "--repo", "kap"]}
        {name: "bot", args: ["index-repos", "--force", "--repo", "bot"]}
        {name: "zcode-bot-kotlin", args: ["index-repos", "--force", "--repo", "zcode-bot-kotlin"]}
        {name: "agent-brain", args: ["index-repos", "--force", "--repo", "agent-brain"]}
    ]
    let results: list<LegResult> = ($legs | each {|leg| run-leg $leg })
    let failed: int = ($results | where {|result| $result.exit_code != 0 } | length)
    {completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), failed: $failed, legs: $results}
        | to json
        | save --force $RESULT
    print ($results | select leg exit_code | table)
    if $failed > 0 { exit 1 }
}
