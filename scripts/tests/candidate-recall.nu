# candidate-recall.nu unit — the rank/answer/evidence legs and the summary of
# one run, with literal hit fixtures: the rank is the FIRST suffix match
# (1-based, 0 = absent), an answer accepts any curated uri, evidence needs one
# hit carrying EVERY needle (and no needles means no claim), and the summary
# separates absent-at-50 from present-beyond-5.
# kind: unit
use std/assert
use ../candidate-recall.nu [rank-of answer-found evidence-found recall-row summarise]

type Count = int
type Flag = bool
type UriText = string
type UriList = list<string>
type NeedleList = list<string>
# boundary: literal hit fixtures stand in for the query CLI's untrusted hits.
type QueryHit = any
type HitRows = list<QueryHit>
# boundary: a literal case stands in for the curated suite's case JSON.
type CaseAnswer = any
type RecallRow = record<id: string, expected: string, rank50: int, in5: Flag, evidence: Flag, answer: Flag>
type RecallRows = list<RecallRow>
type AbsentRow = record<id: string, expected: string>
type AbsentRows = list<AbsentRow>
type BeyondRow = record<id: string, expected: string, rank50: int>
type BeyondRows = list<BeyondRow>
type RecallSummary = record<total: Count, candidateRecall50: Count, candidateRecall50Answer: Count, candidateRecall50Evidence: Count, targetRecall5: Count, absentAt50: AbsentRows, presentBeyond5: BeyondRows>

let canonical: UriText = "/Users/lattenero/Projects/agent-brain/docs/book/C6.md"
let hits: HitRows = [
    {uri: "/Users/lattenero/Projects/other.md", content: "unrelated"}
    {uri: "/Users/lattenero/Projects/agent-brain/docs/book/C6.md", content: "RRF with k = 60"}
    {uri: "/Users/lattenero/Projects/agent-brain/docs/book/C6.md.bak", content: "stale copy"}
]

assert equal (rank-of $hits $canonical) 2 "the rank is 1-based and the FIRST match wins"
assert equal (rank-of [] $canonical) 0 "an absent document ranks 0"
assert equal (rank-of $hits "/Users/lattenero/Projects/agent-brain/docs/book/C6") 0 "suffix-only: a truncated uri does not match"
assert equal (rank-of [{uri: "/x/C6.md.bak", content: ""}] $canonical) 0 "a different file does not match"

assert (answer-found $hits [$canonical]) "the canonical uri answers"
assert (answer-found $hits ["/tmp/alt.md" $canonical]) "any curated alternate answers"
assert (not (answer-found $hits ["/tmp/alt.md"])) "no curated uri is no answer"

assert (evidence-found $hits ["RRF" "60"]) "one hit carrying both needles is evidence"
assert (not (evidence-found $hits ["RRF" "hnsw"])) "a needle no single hit carries is no evidence"
assert (not (evidence-found $hits [])) "no needles declared is no evidence claim"

let case: CaseAnswer = {id: "hybrid-retrieval-literal", question: "how does fusion rank", uri: $canonical, needles: ["rrf" "60"], alternateUris: ["/tmp/alt.md"]}
let row: RecallRow = (recall-row $case $hits)
assert equal $row.id "hybrid-retrieval-literal"
assert equal $row.expected "agent-brain/docs/book/C6.md" "the expected uri is relative to the projects root"
assert equal $row.rank50 2
assert $row.in5 "rank 2 is inside the top five"
assert $row.answer
assert $row.evidence

let missingCase: CaseAnswer = {id: "absent-case", uri: "/Users/lattenero/Projects/nowhere.md"}
let missing: RecallRow = (recall-row $missingCase [])
assert equal $missing.rank50 0
assert (not $missing.in5)
assert (not $missing.answer)
assert (not $missing.evidence) "a case without needles never claims evidence"

let far: RecallRow = {id: "far-case", expected: "x", rank50: 12, in5: false, evidence: true, answer: true}
let rows: RecallRows = [$row $missing $far]
let summary: RecallSummary = (summarise $rows)
assert equal $summary.total 3
assert equal $summary.candidateRecall50 2 "rank > 0 counts as a candidate at 50"
assert equal $summary.candidateRecall50Answer 2
assert equal $summary.candidateRecall50Evidence 2
assert equal $summary.targetRecall5 1 "only rank 2 is inside five"
assert equal ($summary.absentAt50 | get id) ["absent-case"] "absent at 50 is the recall failure class"
assert equal ($summary.presentBeyond5 | get id) ["far-case"] "beyond 5 is the ranking failure class"
assert equal ($summary.presentBeyond5 | get rank50) [12]

print "candidate-recall ok — first suffix rank, curated answers, all-needle evidence, two failure classes"
exit 0
