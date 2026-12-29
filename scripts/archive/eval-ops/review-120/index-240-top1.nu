#!/usr/bin/env nu
# Index the focused pages for the 240-case top-1-only misses.
# aliases: strict

type FilePath = path
type ApiKey = string
type BinPath = path
type Uri = string
type Uris = list<Uri>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const DOCS: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/kotlin-compiler-strategies.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/spring-plugin-annotations.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/bool-data.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/production-gates.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/task-manager-demo.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/all-any-empty.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/into-matrix.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/stream-effect-refresh-menu.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/kotlin-receiver.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/validate-password.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/kapt-vs-ksp.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/adr-one-database.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/respond-async-default.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/fold-stderr.md"
]

def main []: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) { error make {msg: "the local API key file is empty"} }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    ^$BIN index ...$DOCS
}
