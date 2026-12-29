#!/usr/bin/env nu
# Select deterministic, non-holdout source documents for the 61 new review
# questions. Read-only over the live card export and the shipped suites.
# aliases: strict

type Uri = string
type TitleText = string
type SourceGlob = string
type CardText = string
type DocName = string
type RootName = string
type RelativePathText = string
type PathMark = string
type PathMarks = list<PathMark>
type DocNames = list<DocName>
type Uris = list<Uri>
type Names = list<string>
type Count = int
type Quota = int
type Flag = bool
type DirPath = path
type FilePath = path
type Document = record<uri: Uri, title: TitleText, source: SourceGlob, card: CardText>
type ReviewDoc = record<uri: Uri, title: TitleText, source: SourceGlob, card: CardText, root: RootName>
type Documents = list<Document>
type ReviewDocs = list<ReviewDoc>
type Exclusions = record<uris: Uris, names: DocNames>
type CountRow = record<root: RootName, docs: Count>
type CountRows = list<CountRow>
# boundary: suite files are untrusted JSON; only cases[].uri and alternateUris are read.
type SuiteFile = any
type SuiteFiles = list<SuiteFile>

const SUITES: DirPath = "/Users/lattenero/Projects/agent-brain/evals/suites"
const DOCS: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/documents.json"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/candidates.json"
const WANT: Count = 61

const SUITE_NAMES: Names = [
    "production-recall", "holdout-150", "holdout-150-v2", "holdout-240",
    "canon-recall", "naming-recall", "intent-concepts", "real-questions",
    "multi-hop", "recall-core",
]

def root-of [uri: Uri]: nothing -> RootName {
    let after: RelativePathText = ($uri | str replace --regex '^.*?/Projects/' '')
    if $after == $uri { "other" } else { $after | path split | first | default "other" }
}

def blocked-path [uri: Uri]: nothing -> Flag {
    let bad: PathMarks = [
        "/build/", "/.git/", "/node_modules/", "/worktrees/", "/tests/",
        "/docs/answers/", "/eval/artifacts/", "/.gradle/", "/.idea/",
        "/projects/bot/", "/official/commands/", "/official/book/",
        "/official/docs/topics/whatsnew/", "/official/docs/topics/compatibility-guides/",
        "/official/docs/topics/maven/",
    ]
    let lower: Uri = ($uri | str lowercase)
    let base: DocName = ($lower | path basename)
    let secretName: Flag = ($base =~ 'secret|credential|password|private-key|\.env')
    let generic: Flag = ($base =~ '^(00_.*|gsoc.*|.*route-sheet.*|table_of_contents|acknowledgments|index|requirements.*|.*changelog.*|.*license.*|.*contributing.*|compatibility-guide-.*)\.')
    let allowedExt: Flag = ($base =~ '\.(md|kt|nu|sql|kts)$')
    (($bad | any {|part| $part in $lower}) or $secretName or $generic or (not $allowedExt))
}

def excluded [doc: Document, dropped: Exclusions]: nothing -> Flag {
    let name: DocName = ($doc.uri | path basename | str lowercase)
    let hitName: Flag = ($name in $dropped.names)
    let hitUri: Flag = ($dropped.uris | any {|known|
        ($doc.uri == $known) or ($doc.uri | str ends-with $known) or ($known | str ends-with $doc.uri)
    })
    ($hitName or $hitUri)
}

def quota-for [root: RootName]: nothing -> Quota {
    match $root {
        "agent-brain" => 15,
        "zcode-bot-kotlin" => 12,
        "kap" => 8,
        "nushell-kb" => 8,
        "kotlin-kb" => 5,
        "haskell-kb" => 3,
        "theory-kb" => 3,
        "fp-kb" => 3,
        "other" => 4,
        _ => 0,
    }
}

def main []: nothing -> nothing {
    let documents: Documents = (open $DOCS)
    let suites: SuiteFiles = ($SUITE_NAMES | each {|name| open ($SUITES | path join $"($name).json")})
    let uris: Uris = ($suites
        | each {|suite| $suite.cases | each {|case| [$case.uri] ++ ($case | get -o alternateUris | default [])}}
        | flatten
        | flatten
        | uniq)
    let names: DocNames = ($uris | each {|uri| $uri | path basename | str lowercase} | uniq)
    let known: Exclusions = {uris: $uris, names: $names}
    let eligible: ReviewDocs = ($documents
        | where {|doc| (($doc.card | str length) >= 300) and (($doc.title | str trim) | is-not-empty)}
        | where {|doc| $doc.uri | path exists}
        | where {|doc| not (blocked-path $doc.uri)}
        | where {|doc| not (excluded $doc $known)}
        | each {|doc| $doc | insert root (root-of $doc.uri)})
    if ($eligible | length) < $WANT {
        error make {msg: $"only ($eligible | length) eligible documents; need ($WANT)"}
    }
    let picked: ReviewDocs = ($eligible
        | group-by root --to-table
        | each {|row|
            let want: Quota = (quota-for $row.root)
            $row.items | sort-by {|doc| $doc.uri | hash md5} | first $want
        }
        | flatten)
    let pickedUris: Uris = ($picked | get uri)
    let missing: Count = ($WANT - ($picked | length))
    let extra: ReviewDocs = ($eligible
        | where {|doc| $doc.uri not-in $pickedUris}
        | sort-by {|doc| $doc.uri | hash md5}
        | first $missing)
    let selected: ReviewDocs = ($picked ++ $extra)
    let counts: CountRows = ($selected
        | group-by root --to-table
        | each {|row| {root: $row.root, docs: ($row.items | length)}})
    let pool: CountRows = ($eligible
        | group-by root --to-table
        | each {|row| {root: $row.root, docs: ($row.items | length)}})
    $selected | save --force $OUT
    print $"eligible: ($eligible | length) · selected: ($selected | length)"
    print "eligible by root:"
    $pool | sort-by root | table
    print "selected by root:"
    $counts | sort-by root | table
}
