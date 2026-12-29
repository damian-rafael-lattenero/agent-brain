#!/usr/bin/env nu
# Select 120 additional source questions from the retired go-qwen Doc2Query
# snapshot, excluding every URI and question already used by a suite.
# aliases: strict

type Uri = string
type Title = string
type Text = string
type Id = string
type Question = string
type RootName = string
type Count = int
type Flag = bool
type FilePath = path
type DirPath = path
type PathMark = string
type PathMarks = list<PathMark>
type Uris = list<Uri>
type Questions = list<Question>
type Names = list<string>
type MaybeQuestion = oneof<string, nothing>
type CachedDoc = record<uri: Uri, title: Title, questions: Text>
type CachedDocs = list<CachedDoc>
type Candidate = record<uri: Uri, question: Question, root: RootName>
type Candidates = list<Candidate>
type NewCase = record<id: Id, question: Question, uri: Uri>
type NewCases = list<NewCase>
type Exclusions = record<uris: Uris, questions: Questions>
type CountRow = record<root: RootName, docs: Count>
type CountRows = list<CountRow>
# boundary: the go-qwen snapshot and suite files are local JSON; only known fields are read.
type Untrusted = any

const CACHE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/go-qwen-questions.json"
const SUITES: DirPath = "/Users/lattenero/Projects/agent-brain/evals/suites"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/dev-cases.json"
const WANT: Count = 120
const BAD_QUESTION: Text = '\.(kt|kts|nu|py|md|json|sql)\b|command signature|input and output types|what version of|documented for|what is the command type|release date|license|contact email|package declaration|file and line|what is the value of|what file|which file|build\.gradle|mainClass|what does the main function|what is the .*version|which plugins are applied|what is the .* constant'

const SUITE_NAMES: Names = [
    "production-recall", "holdout-150", "holdout-150-v2", "holdout-240",
    "canon-recall", "naming-recall", "intent-concepts", "real-questions",
    "multi-hop", "recall-core",
]

def normalize [text: Text]: nothing -> Text {
    $text | str lowercase | str replace --regex '[^a-z0-9]+' ' ' | str trim
}

def root-of [uri: Uri]: nothing -> RootName {
    let after: Text = ($uri | str replace --regex '^.*?/Projects/' '')
    if $after == $uri { "other" } else { $after | path split | first | default "other" }
}

def blocked [uri: Uri]: nothing -> Flag {
    let bad: PathMarks = ["/build/", "/.git/", "/node_modules/", "/worktrees/", "/tests/", "/docs/answers/", "/eval/artifacts/", "/.gradle/", "/.idea/", "/projects/bot/", "/official/commands/"]
    let lower: Uri = ($uri | str lowercase)
    let base: Text = ($lower | path basename)
    let secret: Flag = ($base =~ 'secret|credential|password|private-key|\.env')
    let extension: Flag = ($base =~ '\.(md|kt|nu|sql|kts)$')
    let boilerplate: Flag = ($base =~ '^(test|build\.gradle\.kts|settings\.gradle\.kts|gradle\.properties|readme\.md|index\.md)$')
    (($bad | any {|part| $part in $lower}) or $secret or (not $extension) or $boilerplate)
}

def usable [question: Question]: nothing -> Flag {
    ((($question | str length) in 12..200) and ($question | str ends-with '?') and (not ($question =~ $BAD_QUESTION)))
}

def question-of [doc: CachedDoc, excluded: Exclusions]: nothing -> MaybeQuestion {
    let lines: Questions = ($doc.questions | lines | each {|line| $line | str replace --regex '^\s*-\s*' '' | str trim} | where {|question| usable $question} | where {|question| (normalize $question) not-in $excluded.questions})
    if ($lines | is-empty) { null } else { $lines | first }
}

def main []: nothing -> nothing {
    let cached: CachedDocs = (open $CACHE)
    let suites: Untrusted = ($SUITE_NAMES | each {|name| open ($SUITES | path join $"($name).json")})
    let allCases: Untrusted = ($suites | get cases | flatten)
    let uris: Uris = ($allCases | each {|case| [$case.uri] ++ ($case | get -o alternateUris | default [])} | flatten | uniq)
    let questions: Questions = ($allCases | each {|case| $case | get -o question | default ""} | where {|question| not ($question | is-empty)} | each {|question| normalize $question} | uniq)
    let excluded: Exclusions = {uris: $uris, questions: $questions}
    let candidates: Candidates = ($cached
        | where {|doc| ($doc.uri | path exists)}
        | where {|doc| not (blocked $doc.uri)}
        | where {|doc| not ($excluded.uris | any {|known| ($doc.uri == $known) or ($doc.uri | str ends-with $known) or ($known | str ends-with $doc.uri)})}
        | each {|doc| let question: MaybeQuestion = (question-of $doc $excluded); if $question == null { null } else { {uri: $doc.uri, question: $question, root: (root-of $doc.uri)} } }
        | where {|row| $row != null})
    if ($candidates | length) < $WANT {
        error make {msg: $"only ($candidates | length) eligible questions; need ($WANT)"}
    }
    let selected: Candidates = ($candidates | sort-by {|row| (normalize $row.question) | hash md5} | first $WANT)
    let casesOut: NewCases = ($selected | enumerate | each {|row| {
        id: $"dev-($row.index + 1)"
        question: $row.item.question
        uri: $row.item.uri
    }})
    let counts: CountRows = ($selected | group-by root --to-table | each {|row| {root: $row.root, docs: ($row.items | length)}})
    $casesOut | save --force $OUT
    print $"selected: ($casesOut | length) new questions · candidates ($candidates | length)"
    $counts | sort-by root | table
}
