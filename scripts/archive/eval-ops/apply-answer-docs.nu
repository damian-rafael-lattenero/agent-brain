#!/Users/lattenero/.local/bin/nu-nightly
# Point the 14 reviewed cases at the purpose-written docs in docs/answers.
# The old canonical becomes an accepted alternate when it still owns the
# needles; an alternate that no longer owns them is dropped and reported.
# Dry-run by default; --apply writes the suite with a backup.

type Override = record<id: string, doc: string, question: string, needles: list<string>, keepAlternates: bool>
type SuiteCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>
type Change = record<id: string, oldUri: string, newUri: string, question: string, needles: list<string>, alternates: list<string>, dropped: list<string>>

const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const ANSWERS: path = "/Users/lattenero/Projects/agent-brain/docs/answers"
const BACKUP: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-recall.pre-answer-docs.json"

const OVERRIDES: list<Override> = [
    {id: "embedding-dimensions-literal", doc: "embedding-dimensions.md", question: "which embedding model does the brain use in production and how many dimensions does it produce?", needles: ["qwen3-embedding-8b", "4096"], keepAlternates: false}
    {id: "jdk-policy-literal", doc: "jdk-policy.md", question: "", needles: [], keepAlternates: true}
    {id: "dream-reconcile-literal", doc: "memory-contradiction-verdict.md", question: "", needles: [], keepAlternates: true}
    {id: "bus-transport-literal", doc: "bus-transports.md", question: "", needles: [], keepAlternates: true}
    {id: "metrics-inventory-literal", doc: "metrics-inventory.md", question: "", needles: [], keepAlternates: true}
    {id: "tailer-dedupe-paraphrase", doc: "tailer-dedupe.md", question: "", needles: [], keepAlternates: true}
    {id: "hybrid-citations-paraphrase", doc: "hybrid-citations.md", question: "", needles: [], keepAlternates: true}
    {id: "kap-slow-embedding-paraphrase", doc: "kap-slow-embedding-retry.md", question: "", needles: [], keepAlternates: true}
    {id: "extraction-schema-paraphrase", doc: "extraction-model.md", question: "", needles: [], keepAlternates: true}
    {id: "memory-dedup-paraphrase", doc: "memory-dedup.md", question: "", needles: [], keepAlternates: true}
    {id: "dream-reconcile-paraphrase", doc: "memory-contradiction-outcome.md", question: "", needles: [], keepAlternates: true}
    {id: "quarantine-reasons-paraphrase", doc: "quarantine-reasons.md", question: "", needles: [], keepAlternates: true}
    {id: "dedup-pairs-not-corruption", doc: "dedup-pairs-not-corruption.md", question: "", needles: [], keepAlternates: true}
    {id: "judge-secrets-durable", doc: "judge-secrets-durability.md", question: "", needles: [], keepAlternates: true}
]

def owns-needles [uri: string, needles: list<string>]: nothing -> bool {
    if not ($uri | path exists) { return false }
    let text: string = (open --raw $uri | str lowercase)
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def main [--apply]: nothing -> nothing {
    let suiteCases: list<SuiteCase> = (open --raw $SUITE | from json | get cases)
    let changes: list<Change> = ($OVERRIDES | each {|override|
        let case: SuiteCase = ($suiteCases | where {|c| $c.id == $override.id} | first)
        let newUri: string = ($ANSWERS | path join $override.doc)
        let question: string = (if $override.question == "" { $case.question } else { $override.question })
        let needles: list<string> = (if ($override.needles | is-empty) { $case.needles } else { $override.needles })
        let pool: list<string> = (if $override.keepAlternates { ([$case.uri] ++ $case.alternateUris | uniq) } else { [] })
        let kept: list<string> = ($pool | where {|uri| owns-needles $uri $needles})
        let dropped: list<string> = ($pool | where {|uri| $uri not-in $kept})
        if not (owns-needles $newUri $needles) {
            error make {msg: $"($override.id): new doc ($newUri) does not own every needle"}
        }
        {
            id: $case.id
            oldUri: $case.uri
            newUri: $newUri
            question: $question
            needles: $needles
            alternates: $kept
            dropped: $dropped
        }
    })
    $changes | select id newUri needles dropped | to json
    print $"cases: ($changes | length) · dropped alternates: ($changes | get dropped | flatten | length)"
    if not $apply {
        print "dry run only; pass --apply to write the suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    open $SUITE | update cases ($suiteCases | each {|case|
        let matching: list<Change> = ($changes | where {|change| $change.id == $case.id})
        if ($matching | is-empty) {
            $case
        } else {
            let change: Change = ($matching | first)
            $case
            | update uri $change.newUri
            | update question $change.question
            | update needles $change.needles
            | update alternateUris $change.alternates
        }
    }) | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
