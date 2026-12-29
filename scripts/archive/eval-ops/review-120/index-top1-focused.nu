#!/usr/bin/env nu
# Index the focused answer pages created for the residual top-1 misses.
# aliases: strict

type FilePath = path
type ApiKey = string
type BinPath = path
type Uri = string
type Uris = list<Uri>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const DOCS: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/memory-half-life.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/memory-forgetting.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/memory-access-bump.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/bus-ordering.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/config-unknown-key.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/migrator-lock-id.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/extraction-model-turns.md"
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
