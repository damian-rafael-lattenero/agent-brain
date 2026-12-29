#!/usr/bin/env nu
# One product query with the cross-encoder stage: the model loads, the stage
# actually rides (`reranked = true`), and the served hit list is a non-empty
# top five. A receipt for the wiring, not a quality claim.
# aliases: strict

type FilePath = path
type ApiKey = string
type BinPath = path
type Moment = datetime
type Elapsed = duration
type Text = string
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
# boundary: the CLI query output is untrusted JSON; reranked and hits[].uri are read.
type QueryResponse = any

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def main [--stage: string = "cross"]: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_RAG_RERANK_STAGE = $stage
    let t0: Moment = (date now)
    let r: ShellRun = (
        ^$BIN query "What does the RetrievalSummary data class contain and what is its cases field?" --k 5 --rerank | complete
    )
    let dt: Elapsed = ((date now) - $t0)
    print $"stage=($stage) exit=($r.exit_code) duration=($dt)"
    # a native crash prints its banner on stderr and still exits 0 from the
    # pipeline's point of view: always surface the tail, not only on failure.
    let tail: Text = ($r.stderr | lines | last 4 | str join " | ")
    print $"stderr-tail: ($tail)"
    if $r.exit_code != 0 {
        print ($r.stderr | str substring 0..1200)
        return
    }
    let q: QueryResponse = ($r.stdout | from json)
    print $"reranked=($q.reranked) hits=($q.hits | length)"
    $q.hits | each {|h| {uri: ($h.uri | path basename)}} | to json --indent 2 | print
}
