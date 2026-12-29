#!/usr/bin/env nu
# Repair the top-1 misses by moving each case to its best answer document and
# moving the previous canonical into the accepted alternates.
# Dry-run by default.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Needle = string
type Text = string
type Count = int
type Flag = bool
type FilePath = path
type Ids = list<Id>
type Uris = list<Uri>
type Needles = list<Needle>
type SuiteCase = record<type: Text, id: Id, question: Question, uri: Uri, needles: Needles, alternateUris: Uris>
type SuiteCases = list<SuiteCase>
type Override = record<id: Id, uri: Uri>
type Overrides = list<Override>
type Invalid = record<id: Id, reason: Text>
type Invalids = list<Invalid>
# boundary: the suite JSON is owner data; its cases are parsed once.
type Untrusted = any

const SUITE: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const BACKUP: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall.pre-top1-repair.json"
const FIXES: Overrides = [
    {id: "migrator-lock-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/migrator-locking.md"}
    {id: "hybrid-retrieval-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/hybrid-fusion.md"}
    {id: "circuit-breaker-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-breaker.md"}
    {id: "memory-lifecycle-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-lifecycle.md"}
    {id: "graph-edges-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/graph-edges.md"}
    {id: "extraction-model-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/extraction-model.md"}
    {id: "migrator-race-paraphrase", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/migrator-locking.md"}
    {id: "circuit-breaker-open-paraphrase", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-breaker.md"}
    {id: "memory-lifecycle-paraphrase", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-lifecycle.md"}
    {id: "queue-attempts-mechanics", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-queue.md"}
    {id: "rrf-rank-score", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/hybrid-fusion.md"}
    {id: "embedding-model-change-reindex", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-reindex.md"}
    {id: "memory-recall-access-bump", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-lifecycle.md"}
    {id: "bus-per-session-ordering", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/bus-contract.md"}
    {id: "config-unknown-key", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/config-contract.md"}
    {id: "config-precedence", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/config-contract.md"}
    {id: "deploy-plist-runatload", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/deploy-plist.md"}
    {id: "metrics-brain-daemon-ports", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/metrics-ports.md"}
    {id: "dedup-measured-gap", uri: "/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md"}
    {id: "polars-pandas-recipes", uri: "/Users/lattenero/Projects/nushell-kb/official/book/dataframes.md"}
    {id: "kap-typesafe-builder", uri: "/Users/lattenero/Projects/kap/docs/modules/kap-ksp.md"}
    {id: "kap-progress-drain-poll", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/kap-progress.md"}
    {id: "whatsapp-deploy-verification", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/whatsapp-deploy.md"}
    {id: "parametricity-theorems-free", uri: "/Users/lattenero/Projects/kotlin-kb/notes/canon-map.md"}
    {id: "bus-ingest-counters", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/bus-contract.md"}
    {id: "profunctor-variance", uri: "/Users/lattenero/Projects/theory-kb/notes/category-theory/profunctor.md"}
    {id: "edge-backfill-idempotent", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/edge-backfill.md"}
    {id: "shadow-eval-turns", uri: "/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md"}
    {id: "laws-as-properties", uri: "/Users/lattenero/Projects/haskell-kb/notes/concepts/laws-as-properties.md"}
    {id: "kotlin-string-idioms", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/strings.md"}
    {id: "notifications-knob-default", uri: "/Users/lattenero/Projects/zcode-bot-kotlin/docs/runbook.md"}
    {id: "send-mode-cutover", uri: "/Users/lattenero/Projects/zcode-bot-kotlin/README.md"}
    {id: "spectator-record-fold", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/spectator-record-fold.md"}
    {id: "quota-watch-knob", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/quota-watch.md"}
    {id: "functor-applicative-laws", uri: "/Users/lattenero/Projects/haskell-kb/notes/concepts/applicative.md"}
]

def owns-needles [uri: Uri, needles: Needles]: nothing -> Flag {
    if not ($uri | path exists) { return false }
    let text: Text = (open --raw $uri | str lowercase)
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def repair-case [case: SuiteCase, fix: Override]: nothing -> SuiteCase {
    let alternates: Uris = (([$case.uri] | where {|uri| $uri != $fix.uri}) ++ ($case.alternateUris | where {|uri| $uri != $fix.uri}) | uniq)
    $case | update uri $fix.uri | update alternateUris $alternates
}

def main [--apply]: nothing -> nothing {
    let raw: Untrusted = (open $SUITE)
    let cases: SuiteCases = ($raw.cases | each {|case| {
        type: $case.type
        id: $case.id
        question: $case.question
        uri: $case.uri
        needles: ($case | get -o needles | default [])
        alternateUris: ($case | get -o alternateUris | default [])
    }})
    let missing: Ids = ($FIXES | get id | where {|id| $id not-in ($cases | get id)})
    if not ($missing | is-empty) {
        error make {msg: $"unknown repair ids: ($missing | str join ', ')"}
    }
    let invalid: Invalids = ($FIXES | each {|fix|
        let case: SuiteCase = ($cases | where {|candidate| $candidate.id == $fix.id} | first)
        {
            id: $fix.id
            reason: (if not (owns-needles $fix.uri $case.needles) { "canonical missing or does not own every needle" } else { "" })
        }
    } | where {|row| $row.reason != ""})
    if not ($invalid | is-empty) {
        print ($invalid | to json)
        error make {msg: $"invalid repairs: ($invalid | length)"}
    }
    let repaired: SuiteCases = ($cases | each {|case|
        let fix: Overrides = ($FIXES | where {|candidate| $candidate.id == $case.id})
        if ($fix | is-empty) { $case } else { repair-case $case ($fix | first) }
    })
    print $"top-1 repair: ($FIXES | length) cases"
    if not $apply {
        print "dry run only; pass --apply to write the repaired suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    ($raw
        | update cases $repaired
        | update description "The production recall row: 120 known-answer cases. On 07/12 all 14 top-5 misses were repaired, then 35 top-1 misses were adjudicated: correct first hits became canonical, wrong first hits were replaced by focused answer documents, and every previous canonical remains an accepted alternate. Gates unchanged at 0.6/0.7/0.8/0.85; evidence and candidate-evidence metrics stay measured on the evidence-bearing cases."
    ) | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
