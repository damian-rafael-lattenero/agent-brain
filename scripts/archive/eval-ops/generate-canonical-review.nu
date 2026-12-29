#!/Users/lattenero/.local/bin/nu-nightly
# Build one self-contained canonical-primary review page from a stored
# production-recall report. Read-only over the report, suite and documents.

type CaseResult = record<id: string, ok: bool, question: string, finalUris: list<string>>
type SuiteCase = record<id: string, uri: string, needles: list<string>, alternateUris: list<string>>
type Suite = record<name: string, cases: list<SuiteCase>>
type Report = record<runId: string, cases: list<CaseResult>>
type Candidate = record<uri: string, label: string, current: bool, accepted: bool, rank: int, exists: bool, line: int, excerpt: string>
type ReviewCase = record<id: string, question: string, canonicalUri: string, needles: list<string>, candidates: list<Candidate>>
type ReviewData = record<runId: string, suiteName: string, generatedAt: string, cases: list<ReviewCase>>
type Snippet = record<text: string, line: int>

const REPORT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-review-source.json"
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const TEMPLATE: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-adjudication.template.html"
const OUT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-adjudication-five-misses.html"
const BEFORE_CHARS: int = 320
const EXCERPT_CHARS: int = 1400
const STOPWORDS: list<string> = [
    "what", "when", "where", "which", "with", "from", "that", "this", "have", "does",
    "did", "the", "and", "for", "how", "why", "are", "was", "were", "into", "through",
    "after", "before", "until", "under", "over", "between", "using", "use", "used",
]

def question-terms [question: string]: nothing -> list<string> {
    $question
    | str lowercase
    | str replace --regex '[^a-z0-9_]+' ' '
    | split row ' '
    | where {|word| ($word | str length) >= 4 and ($word not-in $STOPWORDS)}
    | uniq
    | first 10
}

def nearest-index [text: string, anchors: list<string>]: nothing -> int {
    let found: list<int> = ($anchors
        | each {|anchor| $text | str index-of $anchor}
        | where {|index| $index >= 0})
    if ($found | is-empty) { -1 } else { $found | math min }
}

def snippet [uri: string, needles: list<string>, fallback: list<string>]: nothing -> Snippet {
    if not ($uri | path exists) { return {text: "", line: 0} }
    let text: string = (open --raw $uri | str replace --all "\r" "")
    let lower: string = ($text | str lowercase)
    let needleIndex: int = (nearest-index $lower $needles)
    let fallbackIndex: int = (nearest-index $lower $fallback)
    let candidates: list<int> = ([$needleIndex $fallbackIndex] | where {|index| $index >= 0})
    let index: int = (if ($candidates | is-empty) { 0 } else { $candidates | first })
    let length: int = ($text | str length)
    let start: int = ([($index - $BEFORE_CHARS) 0] | math max)
    let end: int = ([($start + $EXCERPT_CHARS) $length] | math min)
    let before: string = (if $index > 0 { $text | str substring 0..($index - 1) } else { "" })
    {
        text: ($text | str substring $start..$end)
        line: (($before | lines | length) + 1)
    }
}

def rank-in [uris: list<string>, uri: string]: nothing -> int {
    let indexes: list<int> = ($uris | enumerate | where {|row| $row.item == $uri } | get index)
    if ($indexes | is-empty) { 0 } else { ($indexes | first) + 1 }
}

def make-candidate [
    uri: string
    canonical: string
    alternates: list<string>
    finalUris: list<string>
    needles: list<string>
    fallback: list<string>
]: nothing -> Candidate {
    let found: Snippet = (snippet $uri $needles $fallback)
    {
        uri: $uri
        label: ($uri | path basename)
        current: ($uri == $canonical)
        accepted: ($uri in $alternates)
        rank: (rank-in $finalUris $uri)
        exists: ($uri | path exists)
        line: $found.line
        excerpt: $found.text
    }
}

def main []: nothing -> nothing {
    let suite: Suite = (open --raw $SUITE | from json)
    let reportRaw: string = (open --raw $REPORT)
    let report: Report = {
        runId: ($reportRaw | from json | get runId)
        cases: ($reportRaw | from json | get cases | each {|case| {
            id: $case.id
            ok: $case.ok
            question: $case.question
            finalUris: ($case.trace.final | get uri)
        }})
    }
    let missed: list<CaseResult> = ($report.cases | where {|case| not $case.ok})
    let cases: list<ReviewCase> = ($missed | each {|case|
        let spec: SuiteCase = ($suite.cases | where {|candidate| $candidate.id == $case.id } | first)
        let alternates: list<string> = ($spec | get -o alternateUris | default [])
        let finalUris: list<string> = $case.finalUris
        let fallback: list<string> = (question-terms $case.question)
        let uris: list<string> = ([$spec.uri] ++ $alternates ++ $finalUris | uniq)
        {
            id: $case.id
            question: $case.question
            canonicalUri: $spec.uri
            needles: $spec.needles
            candidates: ($uris | each {|uri| make-candidate $uri $spec.uri $alternates $finalUris $spec.needles $fallback})
        }
    })
    let data: ReviewData = {
        runId: $report.runId
        suiteName: $suite.name
        generatedAt: (date now | format date "%Y-%m-%dT%H:%M:%SZ")
        cases: $cases
    }
    let encoded: string = ($data
        | to json
        | encode base64
        | str replace --all "\n" ""
        | str replace --all "\r" "")
    let template: string = (open --raw $TEMPLATE)
    let html: string = ($template | str replace '__REVIEW_DATA__' $encoded)
    $html | save --force $OUT
    print $"canonical review: ($cases | length) cases, ($cases | get candidates | flatten | length) candidate cards"
    print $OUT
}
