# audit-production-suite.nu unit — the audit's pure core, pinned with literal
# fixtures: the expansion puts the canonical uri first and every alternate
# after it (flagged), needles are matched case-insensitively and keep their
# order, a row fails on an absent document or an unowned needle, and the green
# line counts cases, expectations and alternates.
# kind: unit
use std/assert
use ../audit-production-suite.nu [expand-targets missing-needles failed-rows summary-line]

type Text = string
type Flag = bool
type Count = int
type UriList = list<string>
type NeedleList = list<string>
type Target = record<id: string, uri: string, needles: list<string>, alternate: Flag>
type Targets = list<Target>
type AuditRow = record<id: string, uri: string, alternate: Flag, exists: Flag, missing: Text>
type AuditRows = list<AuditRow>
# boundary: literal case fixtures stand in for the curated suite's JSON.
type CaseRow = any
type CaseRows = list<CaseRow>

let cases: CaseRows = [
    {id: "hybrid-retrieval-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/book/C6.md", needles: ["rrf" "60"], alternateUris: ["/tmp/alt-a.md" "/tmp/alt-b.md"]}
    {id: "jdk-policy-literal", uri: "/Users/lattenero/Projects/zcode-bot-kotlin/README.md", needles: ["corretto"]}
]
let targets: Targets = (expand-targets $cases)
assert equal ($targets | length) 4 "the two cases expand to one plus three expectations"
assert equal $targets.0.uri "/Users/lattenero/Projects/agent-brain/docs/book/C6.md" "the canonical uri is first"
assert (not $targets.0.alternate) "the canonical target is not an alternate"
assert equal $targets.0.needles ["rrf" "60"] "the case's needles ride along"
assert equal $targets.1.uri "/tmp/alt-a.md" "alternates keep their curated order"
assert equal $targets.2.uri "/tmp/alt-b.md"
assert ($targets.1.alternate and $targets.2.alternate) "every alternate is flagged"
assert equal ($targets | last | get id) "jdk-policy-literal" "a case without alternates is one target"

let haystack: Text = "Reciprocal Rank Fusion (RRF) with k = 60 over both lanes."
assert equal (missing-needles $haystack ["RRF" "60"]) [] "needles match case-insensitively"
assert equal (missing-needles $haystack ["rrf" "hnsw" "60"]) ["hnsw"] "an unowned needle is reported"
assert equal (missing-needles "" ["corretto"]) ["corretto"] "an empty document owns nothing"
assert equal (missing-needles $haystack ["60" "absent-a" "absent-b"]) ["absent-a" "absent-b"] "needle order is kept"

let rows: AuditRows = [
    {id: "a", uri: "/tmp/a.md", alternate: false, exists: true, missing: ""}
    {id: "b", uri: "/tmp/b.md", alternate: true, exists: true, missing: "hnsw"}
    {id: "c", uri: "/tmp/c.md", alternate: false, exists: false, missing: ""}
]
assert equal ((failed-rows $rows) | get id) ["b" "c"] "a missing document or an unowned needle fails"
assert equal (failed-rows $rows | length) 2
let cleanRows: AuditRows = [{id: "a", uri: "/tmp/a.md", alternate: false, exists: true, missing: ""}]
assert equal (failed-rows $cleanRows) [] "every expectation owned is no failure"

assert equal (summary-line 2 $rows) "production-recall audit: 2/2 cases · 3 expectations · alternate 1 · all own their needles"

print "audit-production-suite ok — canonical first, alternates flagged, needles case-insensitive, failures and green line"
exit 0
