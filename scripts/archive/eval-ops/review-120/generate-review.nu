#!/usr/bin/env nu
# Build the 120-question adjudication page from one deterministic kernel report
# and the provisional suite. Read-only over the report, suite and documents.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Needle = string
type Count = int
type Tag = string
type Text = string
type LineNumber = int
type ClockText = string
type Coin = bool
type FilePath = path
type Ids = list<Id>
type Uris = list<Uri>
type Needles = list<Needle>
type Terms = list<string>
type Anchors = list<string>
type Indexes = list<Count>
type LineCandidates = list<LineNumber>
type Snippet = record<text: Text, line: LineNumber>
type TracedHit = record<uri: Uri>
type TracedHits = list<TracedHit>
type Trace = record<final: TracedHits>
type ReportCase = record<id: Id, question: Question, trace: Trace>
type ReportCases = list<ReportCase>
type ReportFile = record<runId: Id, suite: Text, cases: ReportCases>
type SuiteCase = record<id: Id, uri: Uri, needles: Needles, alternateUris: Uris>
type SuiteCases = list<SuiteCase>
type SuiteFile = record<name: Text, cases: SuiteCases>
type Candidate = record<uri: Uri, label: Text, current: Coin, accepted: Coin, sourceGuess: Coin, rank: Count, exists: Coin, line: LineNumber, excerpt: Text>
type Candidates = list<Candidate>
type ReviewCase = record<id: Id, question: Question, canonicalUri: Uri, needles: Needles, candidates: Candidates>
type ReviewCases = list<ReviewCase>
type Media = record<runId: Id, suiteName: Text, generatedAt: ClockText, cases: ReviewCases>
# boundary: the eval report and suite files are untrusted JSON; only the named fields below are read.
type Untrusted = any

const ROOT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120"
const REPORT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/baseline-report.json"
const SUITE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/provisional-120.json"
const NEW_CASES: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/new-cases.json"
const TEMPLATE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/adjudication.template.html"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall-120.html"
const BEFORE_CHARS: Count = 320
const EXCERPT_CHARS: Count = 1400
const STOPWORDS: Terms = [
    "what", "when", "where", "which", "with", "from", "that", "this", "have", "does",
    "did", "the", "and", "for", "how", "why", "are", "was", "were", "into", "through",
    "after", "before", "until", "under", "over", "between", "using", "use", "used",
]

def question-terms [question: Question]: nothing -> Terms {
    $question
    | str lowercase
    | str replace --regex '[^a-z0-9_]+' ' '
    | split row ' '
    | where {|word| (($word | str length) >= 4) and ($word not-in $STOPWORDS)}
    | uniq
    | first 10
}

def nearest-index [text: Text, anchors: Anchors]: nothing -> LineNumber {
    let found: LineCandidates = ($anchors
        | each {|anchor| $text | str index-of $anchor}
        | where {|index| $index >= 0})
    if ($found | is-empty) { -1 } else { $found | math min }
}

def snippet [uri: Uri, needles: Needles, fallback: Terms]: nothing -> Snippet {
    if not ($uri | path exists) { return {text: "", line: 0} }
    let text: Text = (open --raw $uri | str replace --all "\r" "")
    let lower: Text = ($text | str lowercase)
    let needleIndex: LineNumber = (nearest-index $lower $needles)
    let fallbackIndex: LineNumber = (nearest-index $lower $fallback)
    let candidates: LineCandidates = ([$needleIndex $fallbackIndex] | where {|index| $index >= 0})
    let index: LineNumber = (if ($candidates | is-empty) { 0 } else { $candidates | first })
    let length: Count = ($text | str length)
    let start: Count = ([($index - $BEFORE_CHARS) 0] | math max)
    let end: Count = ([($start + $EXCERPT_CHARS) $length] | math min)
    let before: Text = (if $index > 0 { $text | str substring 0..($index - 1) } else { "" })
    {
        text: ($text | str substring $start..$end)
        line: (($before | lines | length) + 1)
    }
}

def rank-in [uris: Uris, uri: Uri]: nothing -> Count {
    let indexes: Indexes = ($uris | enumerate | where {|row| $row.item == $uri } | get index)
    if ($indexes | is-empty) { 0 } else { ($indexes | first) + 1 }
}

def make-candidate [
    uri: Uri
    canonical: Uri
    alternates: Uris
    finalUris: Uris
    needles: Needles
    fallback: Terms
    fresh: Coin
]: nothing -> Candidate {
    let found: Snippet = (snippet $uri $needles $fallback)
    {
        uri: $uri
        label: ($uri | path basename)
        current: ($uri == $canonical)
        accepted: ($uri in $alternates)
        sourceGuess: ($fresh and ($uri == $canonical))
        rank: (rank-in $finalUris $uri)
        exists: ($uri | path exists)
        line: $found.line
        excerpt: $found.text
    }
}

def main []: nothing -> nothing {
    let suiteRaw: Untrusted = (open $SUITE)
    let reportRaw: Untrusted = (open $REPORT)
    let suite: SuiteFile = {
        name: $suiteRaw.name
        cases: ($suiteRaw.cases | each {|case| {
            id: $case.id
            uri: $case.uri
            needles: ($case | get -o needles | default [])
            alternateUris: ($case | get -o alternateUris | default [])
        }})
    }
    let report: ReportFile = {
        runId: $reportRaw.runId
        suite: $reportRaw.suite
        cases: ($reportRaw.cases | each {|case| {
            id: $case.id
            question: $case.question
            trace: {final: ($case.trace.final | each {|hit| {uri: $hit.uri}})}
        }})
    }
    let freshIds: Ids = (open $NEW_CASES | get id)
    if ($report.cases | length) != ($suite.cases | length) {
        error make {msg: $"report has ($report.cases | length) cases, suite has ($suite.cases | length)"}
    }
    let cases: ReviewCases = ($report.cases | each {|result|
        let spec: SuiteCase = ($suite.cases | where {|candidate| $candidate.id == $result.id } | first)
        let finalUris: Uris = ($result.trace.final | get uri)
        let fallback: Terms = (question-terms $result.question)
        let uris: Uris = ([$spec.uri] ++ $spec.alternateUris ++ $finalUris | uniq)
        let fresh: Coin = ($result.id in $freshIds)
        {
            id: $result.id
            question: $result.question
            canonicalUri: $spec.uri
            needles: $spec.needles
            candidates: ($uris | each {|uri|
                make-candidate $uri $spec.uri $spec.alternateUris $finalUris $spec.needles $fallback $fresh
            })
        }
    })
    let media: Media = {
        runId: $report.runId
        suiteName: $report.suite
        generatedAt: (date now | format date "%Y-%m-%dT%H:%M:%SZ")
        cases: $cases
    }
    let encoded: Text = ($media
        | to json
        | encode base64
        | str replace --all "\n" ""
        | str replace --all "\r" "")
    let template: Text = (open --raw $TEMPLATE)
    let html: Text = ($template | str replace '__REVIEW_DATA__' $encoded)
    $html | save --force $OUT
    let cards: Count = ($cases | get candidates | flatten | length)
    print $"production recall 120 review: ($cases | length) cases · ($cards) candidate cards"
    print $OUT
}
