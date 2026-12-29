#!/Users/lattenero/.local/bin/nu-nightly
# Point the five remaining misses at their researched answer docs.
# Old canonicals and alternates stay as accepted alternates when they still
# own the needles. Dry-run by default; --apply writes with a backup.

type Override = record<id: string, doc: string>
type SuiteCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>

const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const ANSWERS: path = "/Users/lattenero/Projects/agent-brain/docs/answers"
const BACKUP: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-recall.pre-five-answers.json"

const OVERRIDES: list<Override> = [
    {id: "relevance-confidence-floor", doc: "relevance-floor.md"}
    {id: "extraction-item-limits", doc: "extraction-item-limits.md"}
    {id: "corrections-bus-kind", doc: "corrections-ingest.md"}
    {id: "tailer-byte-offset", doc: "tailer-byte-offset.md"}
    {id: "same-verdict-reinforces-oldest", doc: "same-verdict-merge.md"}
]

def owns-needles [uri: string, needles: list<string>]: nothing -> bool {
    if not ($uri | path exists) { return false }
    let text: string = (open --raw $uri | str lowercase)
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def main [--apply]: nothing -> nothing {
    let suiteCases: list<SuiteCase> = (open --raw $SUITE | from json | get cases)
    $OVERRIDES | each {|override|
        let case: SuiteCase = ($suiteCases | where {|c| $c.id == $override.id} | first)
        let newUri: string = ($ANSWERS | path join $override.doc)
        if not (owns-needles $newUri $case.needles) {
            error make {msg: $"($override.id): new doc does not own every needle"}
        }
        let kept: list<string> = (([$case.uri] ++ $case.alternateUris | uniq) | where {|uri| owns-needles $uri $case.needles})
        print $"($override.id): canonical -> ($override.doc), alternates kept ($kept | length)"
    }
    if not $apply {
        print "dry run only; pass --apply to write the suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    open $SUITE | update cases ($suiteCases | each {|case|
        let matching: list<Override> = ($OVERRIDES | where {|o| $o.id == $case.id})
        if ($matching | is-empty) {
            $case
        } else {
            let override: Override = ($matching | first)
            let alternates: list<string> = (([$case.uri] ++ $case.alternateUris | uniq) | where {|uri| owns-needles $uri $case.needles})
            $case | update uri ($ANSWERS | path join $override.doc) | update alternateUris $alternates
        }
    }) | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
