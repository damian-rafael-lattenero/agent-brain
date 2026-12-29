#!/Users/lattenero/.local/bin/nu-nightly
# Add 20 new known-answer cases to production-recall, taking it from 40 to 60.
# Every canonical and alternate must exist and own its needles before writing.
# Dry-run by default; --apply appends the cases with a backup.

type NewCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>

const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const BACKUP: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-recall.pre-60-cases.json"
const BRAIN: string = "/Users/lattenero/Projects/agent-brain"
const BOT: string = "/Users/lattenero/Projects/zcode-bot-kotlin"

const NEW: list<NewCase> = [
    {type: "recall", id: "rrf-rank-score", question: "how does reciprocal rank fusion score a passage across the retrieval legs?", uri: "/Users/lattenero/Projects/agent-brain/docs/book/C6.md", needles: ["60", "rank"], alternateUris: []}
    {type: "recall", id: "relevance-confidence-floor", question: "which cosine similarity floor decides whether a retrieval is relevant?", uri: "/Users/lattenero/Projects/agent-brain/docs/book/C6.md", needles: ["0.55"], alternateUris: ["/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/rag/RagService.kt"]}
    {type: "recall", id: "fulltext-stopword-pitfall", question: "why can the full-text leg return nothing for a natural question?", uri: "/Users/lattenero/Projects/agent-brain/docs/book/C6.md", needles: ["websearch_to_tsquery"], alternateUris: []}
    {type: "recall", id: "embedding-dim-mismatch-startup", question: "what does startup do when the configured embedding dimension does not match the stored one?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-004-embedding-dimension.md", needles: ["refuses", "mismatch"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/embedding-dimensions.md"]}
    {type: "recall", id: "embedding-model-change-reindex", question: "what has to happen when the embedding model changes?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-004-embedding-dimension.md", needles: ["fresh database"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/embedding-dimensions.md"]}
    {type: "recall", id: "quarantine-http-endpoint", question: "which endpoint shows quarantined memory turns?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-008-memory.md", needles: ["/memory/quarantine"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/quarantine-reasons.md"]}
    {type: "recall", id: "extraction-item-limits", question: "what limits does the extraction parser enforce on each item?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-008-memory.md", needles: ["300", "10"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/extraction-model.md"]}
    {type: "recall", id: "memory-recall-access-bump", question: "what happens to last_accessed when memories are returned by search?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-008-memory.md", needles: ["last_accessed"], alternateUris: []}
    {type: "recall", id: "bus-source-of-truth-file", question: "what is the source of truth for bus events?", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/bus-transports.md", needles: ["bus-events.jsonl"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/adr/ADR-003-kafka-is-a-bridge.md"]}
    {type: "recall", id: "bus-per-session-ordering", question: "what ordering does the bus guarantee?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-003-kafka-is-a-bridge.md", needles: ["session"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/bus-transports.md"]}
    {type: "recall", id: "config-unknown-key", question: "what happens when the config file contains an unknown key?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-002-configuration.md", needles: ["unknown key"], alternateUris: []}
    {type: "recall", id: "config-precedence", question: "in which order do environment, file and defaults resolve a config knob?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-002-configuration.md", needles: ["environment", "defaults"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/judge-secrets-durability.md"]}
    {type: "recall", id: "deploy-plist-runatload", question: "which launchd settings does the deploy one-shot plist pin?", uri: "/Users/lattenero/Projects/zcode-bot-kotlin/modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/DeploySpawn.kt", needles: ["RunAtLoad", "KeepAlive"], alternateUris: []}
    {type: "recall", id: "metrics-brain-daemon-ports", question: "which ports expose the brain and daemon metrics endpoints?", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/metrics-inventory.md", needles: ["8765", "9102"], alternateUris: []}
    {type: "recall", id: "corrections-bus-kind", question: "how do the owner's corrections reach the brain?", uri: "/Users/lattenero/Projects/agent-brain/core/src/main/resources/migrations/0010_corrections.sql", needles: ["kind='correction'"], alternateUris: []}
    {type: "recall", id: "tailer-byte-offset", question: "how does the file transport track its position in the bus file?", uri: "/Users/lattenero/Projects/agent-brain/docs/adr/ADR-003-kafka-is-a-bridge.md", needles: ["byte offset"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/bus-transports.md"]}
    {type: "recall", id: "verdict-unparseable-fallback", question: "what verdict does an unparseable judge answer degrade to?", uri: "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt", needles: ["Distinct"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/memory-contradiction-verdict.md"]}
    {type: "recall", id: "dedup-measured-gap", question: "which measured similarity gap separates duplicate memories from merely related ones?", uri: "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryDedup.kt", needles: ["0.8789", "0.9123"], alternateUris: []}
    {type: "recall", id: "same-verdict-reinforces-oldest", question: "what does a Same verdict do to the two rows?", uri: "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt", needles: ["reinforce"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/memory-dedup.md"]}
    {type: "recall", id: "replay-no-salience-bump", question: "what happens when the exact same event, kind and content is inserted twice?", uri: "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt", needles: ["salience"], alternateUris: ["/Users/lattenero/Projects/agent-brain/docs/answers/memory-dedup.md"]}
]

def owns-needles [uri: string, needles: list<string>]: nothing -> bool {
    if not ($uri | path exists) { return false }
    let text: string = (open --raw $uri | str lowercase)
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def main [--apply]: nothing -> nothing {
    let existingIds: list<string> = (open --raw $SUITE | from json | get cases.id)
    let badOwnership: list<string> = ($NEW | where {|case|
        (not (owns-needles $case.uri $case.needles)) or (not ($case.alternateUris | all {|uri| owns-needles $uri $case.needles}))
    } | get id)
    if not ($badOwnership | is-empty) {
        error make {msg: $"needles not owned for: ($badOwnership | str join ', ')"}
    }
    let duplicates: list<string> = ($NEW | where {|case| $case.id in $existingIds} | get id)
    if not ($duplicates | is-empty) {
        error make {msg: $"already in suite: ($duplicates | str join ', ')"}
    }
    print $"validated: ($NEW | length) new cases, all canonicals and alternates own their needles"
    if not $apply {
        print "dry run only; pass --apply to append them"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    open $SUITE | update cases {|row| $row.cases ++ $NEW} | to json | save --force $SUITE
    print $"applied; suite now has (($existingIds | length) + ($NEW | length)) cases; backup: ($BACKUP)"
}
