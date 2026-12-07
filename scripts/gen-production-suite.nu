#!/opt/homebrew/bin/nu
# HISTORICAL generator for evals/suites/production-recall.json. After the
# 05/12 owner review that file is curated: its canonical primaries came from
# human adjudication, not from this remap. The generator refuses to run unless
# REGENERATE_PRODUCTION_SUITE=yes is set deliberately.
#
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
#
# aliases: strict

export type CaseId = string
export type UriText = string
export type UriList = list<UriText>
export type NeedleList = list<UriText>
export type UriPair = record<from: UriText, to: UriText>
export type UriPairs = list<UriPair>
export type NeedlePair = record<case: CaseId, needles: NeedleList>
export type NeedlePairs = list<NeedlePair>
export type AlternatePair = record<case: CaseId, uris: UriList>
export type AlternatePairs = list<AlternatePair>
export type MaybeUri = oneof<UriText, nothing>
export type MaybeNeedles = oneof<NeedleList, nothing>
export type MaybeUris = oneof<UriList, nothing>
export type DescText = string
export type Count = int
export type EnvText = string

# boundary: the suite files and their cases are JSON; id/uri/needles/alternateUris are read.
export type CaseRow = any
export type CaseRows = list<CaseRow>
export type SuiteAnswer = record<cases: CaseRows>

# The four mapping tables, as one explicit input to the rewrite.
export type RemapTables = record<remap: UriPairs, uriOverrides: UriPairs, needleOverrides: NeedlePairs, alternateOverrides: AlternatePairs>

# pure — the first row's target for a key, or null when the table has none.
export def uri-map [pairs: UriPairs, key: UriText]: nothing -> MaybeUri {
    let hit: UriPairs = ($pairs | where from == $key)
    if ($hit | is-empty) { return null }
    ($hit | first).to
}

# pure
export def needles-map [pairs: NeedlePairs, key: CaseId]: nothing -> MaybeNeedles {
    let hit: NeedlePairs = ($pairs | where case == $key)
    if ($hit | is-empty) { return null }
    ($hit | first).needles
}

# pure
export def uris-map [pairs: AlternatePairs, key: CaseId]: nothing -> MaybeUris {
    let hit: AlternatePairs = ($pairs | where case == $key)
    if ($hit | is-empty) { return null }
    ($hit | first).uris
}

# One case rewritten by the tables' precedence: the id override wins, then the
# uri remap, then the case's own uri; a needle override replaces the set and
# an alternate list defaults to none. The tables are an explicit input.
export def remap-case [case: CaseRow, tables: RemapTables]: nothing -> CaseRow {
    let byId: MaybeUri = (uri-map $tables.uriOverrides $case.id)
    let byUri: MaybeUri = (uri-map $tables.remap $case.uri)
    let uri: UriText = ($byId | default ($byUri | default $case.uri))
    let alternates: UriList = (uris-map $tables.alternateOverrides $case.id | default [])
    let needles: MaybeNeedles = (needles-map $tables.needleOverrides $case.id)
    $case
    | update uri $uri
    | update needles {|row| $needles | default $row.needles }
    | insert alternateUris $alternates
}

# Every case rewritten once, in order.
export def remap-cases [cases: CaseRows, tables: RemapTables]: nothing -> CaseRows {
    $cases | each {|case| remap-case $case $tables }
}

# The final guard's count: a uri that left the /Users tree is a mapping bug.
export def foreign-uris [cases: CaseRows]: nothing -> Count {
    $cases | where {|c| not ($c.uri | str starts-with '/Users') } | length
}

export const remap: UriPairs = [
    {from: '/migrator-lock.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'}
    {from: '/embedding-dimensions.md', to: '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-004-embedding-dimension.md'}
    {from: '/bus-contract.md', to: '/Users/lattenero/Projects/agent-brain/docs/book/C2.md'}
    {from: '/hybrid-retrieval.md', to: '/Users/lattenero/Projects/agent-brain/docs/book/C6.md'}
    {from: '/message-storm.md', to: '/Users/lattenero/Projects/bot/docs/F-CODES.md'}
    {from: '/jdk-policy.md', to: '/Users/lattenero/Projects/zcode-bot-kotlin/README.md'}
    {from: '/tailer-truncation.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/bus/FileTailer.kt'}
    {from: '/kap-timeout-retry.md', to: '/Users/lattenero/Projects/kap/docs/modules/kap-resilience.md'}
    {from: '/circuit-breaker.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/embeddings/ProviderResilience.kt'}
    {from: '/telegram-black-box.md', to: '/Users/lattenero/Projects/agent-brain/tools/e2e-real/driver.py'}
    {from: '/memory-lifecycle.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt'}
    {from: '/memory-dedup.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryDedup.kt'}
    {from: '/dream-reconcile.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Dream.kt'}
    {from: '/graph-edges.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Edges.kt'}
    {from: '/bus-transport.md', to: '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-003-kafka-is-a-bridge.md'}
    {from: '/metrics-monitoring.md', to: '/Users/lattenero/Projects/agent-brain/docs/observability.md'}
    {from: '/extraction-model.md', to: '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'}
    {from: '/embedding-incident.md', to: '/Users/lattenero/Projects/kap/docs/modules/kap-resilience.md'}
    {from: '/chat-timeout-ownership.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/Brain.kt'}
    {from: '/breaker-defer-economics.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'}
    {from: '/extraction-sequential.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'}
    {from: '/dedup-lifecycle.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt'}
    {from: '/config-durability.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'}
    {from: '/hnsw-vectors.md', to: '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'}
    {from: '/quarantine.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt'}
    {from: '/worker-queue.md', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'}
]

# Per-case corrections where the fixture's wording and the production
# document differ. The override is keyed by case id, so a case can point at
# the source that OWNS its answer rather than the fixture's mirror.
export const uriOverrides: UriPairs = [
    {from: 'message-storm-literal', to: '/Users/lattenero/Projects/bot/src/zcode_bot/reasoning.py'}
    {from: 'migrator-race-paraphrase', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/db/Migrator.kt'}
    {from: 'memory-lifecycle-literal', to: '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt'}
    {from: 'graph-traversal-law-paraphrase', to: '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'}
    # Answer-owning EXPLAINERS, not the code that merely contains a constant.
    # A canonical target must let a reader answer the question from this file.
    {from: 'migrator-lock-literal', to: '/Users/lattenero/Projects/agent-brain/docs/adr/0007-sqldelight-typed-migration.md'}
    {from: 'dream-reconcile-literal', to: '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'}
    {from: 'why-chat-timeout-dead', to: '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'}
    {from: 'dedup-pairs-not-corruption', to: '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'}
    {from: 'judge-secrets-durable', to: '/Users/lattenero/Projects/agent-brain/docs/adr/ADR-002-configuration.md'}
    {from: 'queue-attempts-mechanics', to: '/Users/lattenero/Projects/agent-brain/docs/concept-map.md'}
]

# The audit's second failure mode: a correct target with a stale needle set.
# Every replacement is a fact the target actually contains; the audit script
# verifies all of them on disk.
export const needleOverrides: NeedlePairs = [
    {case: 'hybrid-retrieval-literal', needles: ['rrf' '60']}
    {case: 'tailer-truncation-literal', needles: ['truncated or rotated' 'restarts from zero']}
    {case: 'circuit-breaker-literal', needles: ['DEFAULT_BREAKER_FAILURES = 5']}
    {case: 'memory-lifecycle-literal', needles: ['"memory_half_life_days" to 30']}
    {case: 'bus-rotated-file-paraphrase', needles: ['truncated or rotated' 'malformed']}
    {case: 'message-storm-literal', needles: ['12:33 storm' 'list index']}
    {case: 'message-storm-postmortem-paraphrase', needles: ['storm of the unstable list-index key' 'regression-pinned']}
    {case: 'telegram-readback-paraphrase', needles: ['telethon' 'reads the chat back']}
    {case: 'migrator-race-paraphrase', needles: ['pg_advisory_lock' 'advisory lock']}
    {case: 'circuit-breaker-open-paraphrase', needles: ['DEFAULT_BREAKER_FAILURES = 5']}
    {case: 'memory-lifecycle-paraphrase', needles: ['FORGET_FLOOR' '0.125' 'forgotten']}
    {case: 'graph-traversal-law-paraphrase', needles: ['union all' '223 ms']}
    {case: 'extraction-concurrency', needles: ['one turn at a time' 'runner']}
]

# Multi-URI expectations: the 02/12 audit found another top-50 document carrying
# every needle for these cases. Canonical stays first for the exact-URI gate;
# answer@5 and the evidence candidate gate accept any curated uri.
export const alternateOverrides: AlternatePairs = [
    {case: 'jdk-policy-literal', uris: [
        '/Users/lattenero/Projects/agent-brain/build.gradle.kts'
        '/Users/lattenero/Projects/kap/.github/workflows/publish.yml'
    ]}
    {case: 'memory-dedup-literal', uris: ['/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt']}
    {case: 'dream-reconcile-literal', uris: [
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Reconcile.kt'
        '/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/eval/MemoryEvalLegs.kt'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/eval/Suite.kt'
        '/Users/lattenero/Projects/agent-brain/HANDOFF.md'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryReconciler.kt'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Dream.kt'
    ]}
    {case: 'tailer-dedupe-paraphrase', uris: [
        '/Users/lattenero/Projects/agent-brain/core/src/main/resources/migrations/0010_corrections.sql'
        '/Users/lattenero/Projects/agent-brain/docs/book/A2.md'
        '/Users/lattenero/Projects/agent-brain/core/src/main/resources/migrations/0001_init.sql'
    ]}
    {case: 'jdk-casks-paraphrase', uris: ['/Users/lattenero/Projects/agent-brain/build.gradle.kts']}
    {case: 'memory-dedup-paraphrase', uris: [
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt'
        '/Users/lattenero/Projects/agent-brain/docs/book/C4.md'
        '/Users/lattenero/Projects/zcode-bot-kotlin/docs/runbook.md'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Reconcile.kt'
    ]}
    {case: 'dream-reconcile-paraphrase', uris: [
        '/Users/lattenero/Projects/agent-brain/core/src/main/resources/migrations/0006_memory_invalidation.sql'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/eval/MemoryEvalLegs.kt'
        '/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt'
    ]}
    {case: 'why-chat-timeout-dead', uris: [
        '/Users/lattenero/Projects/zcode-bot-kotlin/modules/channel/src/main/kotlin/dev/lattenero/bot/channel/ChannelClient.kt'
        '/Users/lattenero/Projects/bot/src/zcode_bot/workers.py'
        '/Users/lattenero/Projects/bot/README.md'
    ]}
    {case: 'dedup-pairs-not-corruption', uris: ['/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt']}
    {case: 'judge-secrets-durable', uris: ['/Users/lattenero/Projects/zcode-bot-kotlin/modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/DeploySpawn.kt']}
    {case: 'queue-attempts-mechanics', uris: [
        '/Users/lattenero/Projects/bot/src/zcode_bot/poller.py'
        '/Users/lattenero/Projects/agent-brain/docs/book/G-answers.md'
    ]}
    # The 02/12 Qwen trace added these: each document owns the answer and was
    # already inside the curated top five, so only the label was too narrow.
    {case: 'embedding-dimensions-literal', uris: ['/Users/lattenero/Projects/agent-brain/docs/book/C5.md']}
    {case: 'bus-transport-literal', uris: ['/Users/lattenero/Projects/agent-brain/docs/book/C2.md']}
    {case: 'hybrid-citations-paraphrase', uris: ['/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/rag/RagService.kt']}
    {case: 'kap-slow-embedding-paraphrase', uris: ['/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/rag/EmbedPipeline.kt']}
    {case: 'quarantine-reasons-paraphrase', uris: ['/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt']}
    {case: 'graph-traversal-law-paraphrase', uris: ['/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md']}
]

# The guarded entry point: production-recall.json is owner-curated, so the
# generator refuses to run unless the env var is set deliberately.
def main []: nothing -> nothing {
    let deliberate: EnvText = (($env | get --optional REGENERATE_PRODUCTION_SUITE) | default "no")
    if $deliberate != "yes" {
        error make {msg: "production-recall.json is owner-curated; set REGENERATE_PRODUCTION_SUITE=yes only to rebuild deliberately"}
    }
    let tables: RemapTables = {
        remap: $remap
        uriOverrides: $uriOverrides
        needleOverrides: $needleOverrides
        alternateOverrides: $alternateOverrides
    }
    let rc: SuiteAnswer = (open evals/suites/recall-core.json)
    let rq: SuiteAnswer = (open evals/suites/real-questions.json)
    let cases: CaseRows = (remap-cases ($rc.cases ++ $rq.cases) $tables)
    let desc: DescText = 'DRAFT ground truth of the production row (the brain-instrument unit): the 41 known-answer questions of recall-core and real-questions, meant to run LIVE (kind recall, nothing seeded — the EvalRunner live branch keeps the production query log real traffic). The 30/11 first live run scored 0/41 because the expected FIXTURE basenames never existed in the production corpus; the 01/12 remap in scripts/gen-production-suite.nu rewrites every case uri to the production document that carries the same knowledge. The 01/12 audit (scripts/audit-production-suite.nu) verifies all 41 targets exist and own every needle; its 11 corrections are encoded as per-case overrides here. The 02/12 audit classified 11 exact-URI misses as valid alternative answers; alternateUris records those documents, while the canonical uri remains the exact gate. The 02/12 Qwen evidence trace added seven more valid alternates already inside the top five. Product gates answerGate 0.70 (multi-URI answer@5) and evidenceGate 0.80 (a supporting hit in the top five) are the primary product metrics; candidateGate 0.85 grades evidence-bearing candidates at depth 50. None of them changes the canonical 0.6 gate, and the CLI requires every declared gate. No test fixture is a target; gates move only as a reviewable diff, never a silent relaxation.'
    {
        name: 'production-recall'
        kind: 'recall'
        gate: 0.6
        answerGate: 0.7
        evidenceGate: 0.8
        candidateGate: 0.85
        live: true
        description: $desc
        cases: $cases
    } | save --force evals/suites/production-recall.json
    let check: SuiteAnswer = (open evals/suites/production-recall.json)
    let foreign: Count = (foreign-uris $check.cases)
    print $"cases: ($check.cases | length) · live: ($check.live) · gate: ($check.gate) · foreign uris left: ($foreign)"
}
