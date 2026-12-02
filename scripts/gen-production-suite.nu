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
    '/message-storm.md': '/Users/lattenero/Projects/bot/docs/F-CODES.md'
    '/jdk-policy.md': '/Users/lattenero/Projects/zcode-bot-kotlin/README.md'
    '/tailer-truncation.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/bus/FileTailer.kt'
    '/kap-timeout-retry.md': '/Users/lattenero/Projects/kap/docs/modules/kap-resilience.md'
    '/circuit-breaker.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/embeddings/ProviderResilience.kt'
    '/telegram-black-box.md': '/Users/lattenero/Projects/agent-brain/tools/e2e-real/driver.py'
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
    '/extraction-sequential.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'
    '/dedup-lifecycle.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt'
    '/config-durability.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'
    '/hnsw-vectors.md': '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'
    '/quarantine.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt'
    '/worker-queue.md': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'
}
# Per-case corrections where the fixture's wording and the production
# document differ. The override is keyed by case id, so a case can point at
# the source that OWNS its answer rather than the fixture's mirror.
let uriOverrides: record = {
    'message-storm-literal': '/Users/lattenero/Projects/bot/src/zcode_bot/reasoning.py'
    'migrator-race-paraphrase': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/db/Migrator.kt'
    'memory-lifecycle-literal': '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'
    'graph-traversal-law-paraphrase': '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'
    # Answer-owning EXPLAINERS, not the code that merely contains a constant.
    # A canonical target must let a reader answer the question from this file.
    'migrator-lock-literal': '/Users/lattenero/Projects/agent-brain/docs/adr/0007-sqldelight-typed-migration.md'
    'dream-reconcile-literal': '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'
    'why-chat-timeout-dead': '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'
    'dedup-pairs-not-corruption': '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'
    'judge-secrets-durable': '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-002-configuration.md'
    'queue-attempts-mechanics': '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'
}
# The audit's second failure mode: a correct target with a stale needle set.
# Every replacement is a fact the target actually contains; the audit script
# verifies all of them on disk.
let needleOverrides: record = {
    'hybrid-retrieval-literal': ['rrf', '60']
    'tailer-truncation-literal': ['truncated or rotated', 'restarts from zero']
    'circuit-breaker-literal': ['DEFAULT_BREAKER_FAILURES = 5']
    'memory-lifecycle-literal': ['"memory_half_life_days" to 30']
    'bus-rotated-file-paraphrase': ['truncated or rotated', 'malformed']
    'message-storm-literal': ['12:33 storm', 'list index']
    'message-storm-postmortem-paraphrase': ['storm of the unstable list-index key', 'regression-pinned']
    'telegram-readback-paraphrase': ['telethon', 'reads the chat back']
    'migrator-race-paraphrase': ['pg_advisory_lock', 'advisory lock']
    'circuit-breaker-open-paraphrase': ['DEFAULT_BREAKER_FAILURES = 5']
    'memory-lifecycle-paraphrase': ['FORGET_FLOOR', '0.125', 'forgotten']
    'graph-traversal-law-paraphrase': ['union all', '223 ms']
    'extraction-concurrency': ['one turn at a time', 'runner']
}
let rc: record = (open evals/suites/recall-core.json)
let rq: record = (open evals/suites/real-questions.json)
let cases: list = (($rc.cases ++ $rq.cases) | each {|c|
    let uri: string = ($uriOverrides | get --optional ($c.id) | default ($remap | get --optional ($c.uri) | default ($c.uri)))
    $c
    | update uri $uri
    | update needles {|row| $needleOverrides | get --optional ($row.id) | default ($row.needles) }
})
let desc: string = 'DRAFT ground truth of the production row (the brain-instrument unit): the 41 known-answer questions of recall-core and real-questions, meant to run LIVE (kind recall, nothing seeded — the EvalRunner live branch keeps the production query log real traffic). The 30/11 first live run scored 0/41 because the expected FIXTURE basenames never existed in the production corpus; the 01/12 remap in scripts/gen-production-suite.nu rewrites every case uri to the production document that carries the same knowledge. The 01/12 audit (scripts/audit-production-suite.nu) verifies all 41 targets exist and own every needle; its 11 corrections are encoded as per-case overrides here. Six canonical EXPLAINER docs replace code constants where a production document owns the answer; no test fixture is a target. Gate 0.6 is provisional and moves only as a reviewable diff, never a silent relaxation.'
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
