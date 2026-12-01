#!/opt/homebrew/bin/nu
# gen-production-suite.nu — one-shot generator for evals/suites/production-recall.json:
# the 41 known-answer cases of recall-core + real-questions, fused into a LIVE
# suite (kind recall, gate 0.6). A generator, not a hand-written file: the cases
# stay byte-identical to their suites, and a change upstream re-runs this.
#
# The remap (measured 01/12, commits the 30/11 diagnosis): the fixtures carry the
# knowledge under their own basenames, which the production corpus never held
# (SQL: 0 of 41 present) — so every case's expected uri is rewritten to the
# production document carrying the same knowledge. Each target below was
# verified in the index (needles present in the document's content). The suite
# matcher is suffix-based (`uri.endsWith(case.uri)`), so the full absolute uri
# is the safest spelling; a fixture the map does not know keeps its own uri and
# shows up in the live run as the honest miss it is.
let remap: record = {
    '/migrator-lock.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'
    '/embedding-dimensions.md': '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-004-embedding-dimension.md'
    '/bus-contract.md': '/Users/lattenero/Projects/agent-brain/docs/book/C2.md'
    '/hybrid-retrieval.md': '/Users/lattenero/Projects/agent-brain/docs/book/C6.md'
    '/message-storm.md': '/Users/lattenero/Projects/bot/README.md'
    '/jdk-policy.md': '/Users/lattenero/Projects/zcode-bot-kotlin/README.md'
    '/tailer-truncation.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/bus/FileTailer.kt'
    '/kap-timeout-retry.md': '/Users/lattenero/Projects/kap/docs/modules/kap-resilience.md'
    '/circuit-breaker.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/embeddings/ProviderResilience.kt'
    '/telegram-black-box.md': '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-006-test-tiers.md'
    '/memory-lifecycle.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt'
    '/memory-dedup.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryDedup.kt'
    '/dream-reconcile.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Dream.kt'
    '/graph-edges.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Edges.kt'
    '/bus-transport.md': '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-003-kafka-is-a-bridge.md'
    '/metrics-monitoring.md': '/Users/lattenero/Projects/agent-brain/docs/observability.md'
    '/extraction-model.md': '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'
    '/embedding-incident.md': '/Users/lattenero/Projects/kap/docs/modules/kap-resilience.md'
    '/chat-timeout-ownership.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/Brain.kt'
    '/breaker-defer-economics.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'
    '/extraction-sequential.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt'
    '/dedup-lifecycle.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt'
    '/config-durability.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'
    '/hnsw-vectors.md': '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'
    '/quarantine.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt'
    '/worker-queue.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'
}
let rc: record = (open evals/suites/recall-core.json)
let rq: record = (open evals/suites/real-questions.json)
let cases: list = (($rc.cases ++ $rq.cases) | each {|c|
    $c | update uri {|row| $remap | get --optional ($row.uri) | default ($row.uri) }
})
let desc: string = 'DRAFT ground truth of the production row (the brain-instrument unit): the 41 known-answer questions of recall-core and real-questions, meant to run LIVE (kind recall, nothing seeded — the EvalRunner live branch keeps the production query log real traffic). The 30/11 first live run scored 0/41 because the expected FIXTURE basenames never existed in the production corpus; the 01/12 remap in scripts/gen-production-suite.nu rewrites every case uri to the production document that carries the same knowledge (each verified in the index). Gate 0.6 is provisional and moves only as a reviewable diff, never a silent relaxation.'
{
    name: 'production-recall'
    kind: 'recall'
    gate: 0.6
    live: true
    description: $desc
    cases: $cases
} | save --force evals/suites/production-recall.json
let check: record = (open evals/suites/production-recall.json)
let foreign: int = ($check.cases | where {|c| not ($c.uri | str starts-with '/Users') } | length)
print $"cases: ($check.cases | length) · live: ($check.live) · gate: ($check.gate) · foreign uris left: ($foreign)"
