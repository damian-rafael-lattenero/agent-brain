# brain-dream.nu unit — the one honest line and the failure headline: the line
# carries the report's six numbers and the artifact's basename; the failure
# folds to the LAST stderr line, and an empty capture says so.
# kind: unit
use std/assert
use ../brain-dream.nu [why-line dream-line]

type ErrorText = string
type WhyText = string
type LineText = string
type ModeText = string
type ArtifactPath = string
# boundary: the dream CLI's report is untrusted JSON; the six counts are read.
type DreamReport = any

assert equal (why-line "") "no stderr"
assert equal (why-line "boom") "boom"
let multi: ErrorText = "warning: retry
error: the extractor returned no JSON"
assert equal (why-line $multi) "error: the extractor returned no JSON"

let report: DreamReport = {scanned: 12, clusters: 3, judged: 3, invalidated: 1, merged: 2, distinct: 9}
let mode: ModeText = "apply"
let artifact: ArtifactPath = "/Users/lattenero/Projects/agent-brain/evals/artifacts/dream-20261206-030000.json"
let line: LineText = (dream-line $report $mode $artifact)
assert equal $line "😴 dream apply: scanned 12 · clusters 3 · judged 3 · invalidated 1 · merged 2 · distinct 9 · artifact dream-20261206-030000.json"

let dry: LineText = (dream-line $report "dry-run" "/tmp/dream-dry.json")
assert ($dry | str starts-with "😴 dream dry-run: scanned 12")
assert ($dry | str ends-with "artifact dream-dry.json")

print "brain-dream ok — six numbers and the basename, failure folds to the last stderr line"
exit 0
