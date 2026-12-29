#!/usr/bin/env nu
# Index every answer document added or strengthened for the top-1 repair.
# aliases: strict

type FilePath = path
type ApiKey = string
type BinPath = path
type Uri = string
type Uris = list<Uri>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const DOCS: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/migrator-locking.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-breaker.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/memory-lifecycle.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/memory-queue.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/bus-contract.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/config-contract.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/metrics-ports.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/whatsapp-deploy.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/kap-progress.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/spectator-record-fold.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/quota-watch.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/deploy-plist.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-reindex.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/edge-backfill.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/graph-edges.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/hybrid-fusion.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/extraction-model.md"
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
