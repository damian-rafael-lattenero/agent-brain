#!/usr/bin/env nu
# Index the five answer documents created for the repaired retrieval misses.
# aliases: strict

type FilePath = path
type ApiKey = string
type BinPath = path
type Uri = string
type Uris = list<Uri>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const DOCS: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/telegram-readback.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/chat-timeout-dead.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/string-commands-operators.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/kap-zipv.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/kap-resilience-benchmarks.md"
]

def main []: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) {
        error make {msg: "the local API key file is empty"}
    }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    ^$BIN index ...$DOCS
}
