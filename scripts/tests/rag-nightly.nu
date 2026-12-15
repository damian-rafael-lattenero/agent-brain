# The launchd entry point reads the durable embedding key once; a missing file
# produces no key, so main preserves an explicitly configured environment.
# kind: unit
# kind: e2e
use std/assert
use /Users/lattenero/Projects/agent-brain/scripts/rag-nightly.nu [read-embedding-key score-line night-ok]

type Score = record<passed: int, total: int, gate: float, ok: bool, misses: list<string>>
type Line = string

let embed: Score = {passed: 7, total: 8, gate: 0.8, ok: true, misses: []}
let rerank: Score = {passed: 8, total: 8, gate: 0.8, ok: true, misses: []}
assert (night-ok $embed $rerank) "both axes above their gate is a green night"
assert (not (night-ok $embed ($rerank | update passed 5 | update ok false))) "a rerank miss is a red night"
let line: Line = (score-line $embed $rerank)
assert equal $line "embed 7/8 · rerank 8/8" "the Telegram line names both axes"

assert equal (read-embedding-key "/Users/lattenero/Projects/agent-brain/scripts/tests/fake-api-key.txt") "test-opencode-key"
assert equal (read-embedding-key "/Users/lattenero/Projects/agent-brain/scripts/tests/absent-api-key.txt") ""

print "rag-nightly key relay ok — durable key read once, missing file is empty"
