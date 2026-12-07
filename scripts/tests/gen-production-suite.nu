# gen-production-suite.nu unit — the remap's precedence, pinned twice: with
# literal tables (the function's law) and with the module's own tables (the
# production mapping). id override beats uri remap beats the case's own uri;
# a needle override replaces the set; alternates default to none.
# kind: unit
use std/assert
use ../gen-production-suite.nu [uri-map needles-map uris-map remap-case remap-cases foreign-uris remap uriOverrides needleOverrides alternateOverrides]

type CaseId = string
type UriText = string
type UriList = list<string>
type NeedleList = list<string>
type UriPair = record<from: UriText, to: UriText>
type UriPairs = list<UriPair>
type NeedlePair = record<case: CaseId, needles: NeedleList>
type NeedlePairs = list<NeedlePair>
type AlternatePair = record<case: CaseId, uris: UriList>
type AlternatePairs = list<AlternatePair>
type RemapTables = record<remap: UriPairs, uriOverrides: UriPairs, needleOverrides: NeedlePairs, alternateOverrides: AlternatePairs>
# boundary: literal cases stand in for the suites' untrusted case JSON.
type CaseRow = any
type CaseRows = list<CaseRow>

# The lookup itself: first row wins, an absent key is null.
let tables: RemapTables = {
    remap: [{from: "/a.md", to: "/prod/a.md"} {from: "/b.md", to: "/prod/b.md"}]
    uriOverrides: [{from: "case-a", to: "/owned/a.md"}]
    needleOverrides: [{case: "case-a", needles: ["alpha" "beta"]}]
    alternateOverrides: [{case: "case-a", uris: ["/alt/one.md"]}]
}
assert equal (uri-map $tables.remap "/a.md") "/prod/a.md"
assert equal (uri-map $tables.remap "/nowhere.md") null "an unmapped uri is null, never a guess"
assert equal (needles-map $tables.needleOverrides "case-a") ["alpha" "beta"]
assert equal (uris-map $tables.alternateOverrides "case-a") ["/alt/one.md"]
assert equal (uris-map $tables.alternateOverrides "case-z") null

# The precedence law with the literal tables.
let owned: CaseRow = {id: "case-a", uri: "/a.md", needles: ["old"]}
let rewritten: CaseRow = (remap-case $owned $tables)
assert equal $rewritten.uri "/owned/a.md" "the id override beats the uri remap"
assert equal $rewritten.needles ["alpha" "beta"] "a needle override replaces the set"
assert equal $rewritten.alternateUris ["/alt/one.md"]

let plain: CaseRow = {id: "case-b", uri: "/b.md", needles: ["keep"]}
let remapped: CaseRow = (remap-case $plain $tables)
assert equal $remapped.uri "/prod/b.md" "without an id override the uri remap applies"
assert equal $remapped.needles ["keep"] "without a needle override the case keeps its own"
assert equal $remapped.alternateUris [] "without alternates the list is empty"

let unknown: CaseRow = {id: "case-c", uri: "/unmapped.md", needles: ["x"]}
let kept: CaseRow = (remap-case $unknown $tables)
assert equal $kept.uri "/unmapped.md" "an unmapped case keeps its own uri"

let batch: CaseRows = (remap-cases [$owned $plain $unknown] $tables)
assert equal ($batch | get uri) ["/owned/a.md" "/prod/b.md" "/unmapped.md"] "cases are rewritten in order"

# The production mapping: the tables the generator actually ships.
let productionTables: RemapTables = {
    remap: $remap
    uriOverrides: $uriOverrides
    needleOverrides: $needleOverrides
    alternateOverrides: $alternateOverrides
}
let storm: CaseRow = (remap-case {id: "message-storm-literal", uri: "/message-storm.md", needles: ["12:33 storm"]} $productionTables)
assert equal $storm.uri "/Users/lattenero/Projects/bot/src/zcode_bot/reasoning.py" "the id override owns the answer, not the remap"
assert equal $storm.needles ["12:33 storm" "list index"] "the production needle set is the curated one"

let tailer: CaseRow = (remap-case {id: "unknown-case", uri: "/tailer-truncation.md", needles: ["truncated or rotated"]} $productionTables)
assert equal $tailer.uri "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/bus/FileTailer.kt" "the fixture basename maps to the production document"

let hybrid: CaseRow = (remap-case {id: "hybrid-retrieval-literal", uri: "/hybrid-retrieval.md", needles: ["old"]} $productionTables)
assert equal $hybrid.needles ["rrf" "60"]
assert equal $hybrid.uri "/Users/lattenero/Projects/agent-brain/docs/book/C6.md"

let jdk: CaseRow = (remap-case {id: "jdk-policy-literal", uri: "/jdk-policy.md", needles: ["corretto"]} $productionTables)
assert equal ($jdk.alternateUris | length) 2 "the curated alternates ride along"

let foreign: CaseRows = [{uri: "/Users/lattenero/Projects/x.md"} {uri: "relative/y.md"}]
assert equal (foreign-uris $foreign) 1 "a uri outside /Users is the mapping bug the guard counts"
assert equal (foreign-uris [{uri: "/Users/lattenero/Projects/x.md"}]) 0

print "gen-production-suite ok — precedence, needle/alternate overrides, production mapping, foreign guard"
exit 0
