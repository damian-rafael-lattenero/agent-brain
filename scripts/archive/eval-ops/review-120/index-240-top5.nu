#!/usr/bin/env nu
# Index the twelve focused answer pages for the 240-case top-5 misses.
# aliases: strict

type FilePath = path
type ApiKey = string
type BinPath = path
type Uri = string
type Uris = list<Uri>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const DOCS: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/giftsmenu-parse.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/run-all-failures.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/sh-quote.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/questions-bounded-loop.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/json-or-null.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/ram-clean-log.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/emit-to.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/law-runs-field.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/core-benchmark-jmh.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/poll-spelling.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/watch-run.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/free-forgetful-isomorphism.md"
]

def main []: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) { error make {msg: "the local API key file is empty"} }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    ^$BIN index ...$DOCS
}
