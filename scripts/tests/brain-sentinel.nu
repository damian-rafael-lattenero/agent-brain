# brain-sentinel.nu unit — the two pure laws of the watcher:
# normalize-detail collapses an untrusted detail shape ONCE (string, list,
# anything else), and transitions fires alerts on CHANGES only: a layer is a
# silent CANDIDATE on its first failed pass, DOWN only after two consecutive
# failures, and recovery speaks immediately. The sentinel's own main is
# sourced but never run (exit 0 below).
# kind: unit
use std/assert
source ../brain-sentinel.nu

type DetailText = string
type LayerName = string
type LayerNames = list<LayerName>
type LayerVerdict = record<layer: LayerName, check: string, ok: bool, detail: string, hint: string>
type LayerVerdicts = list<LayerVerdict>
type TransitionRow = record<bad: LayerVerdicts, nowDown: LayerNames, downs: LayerVerdicts, ups: LayerNames, seen: LayerNames>

# Detail shapes: string kept, list joined, everything else stringified.
assert equal (normalize-detail "status ok") "status ok"
assert equal (normalize-detail ["mcp down" "plugin stale"]) "mcp down; plugin stale"
assert equal (normalize-detail 7) "7"
assert equal (normalize-detail true) "true"

let ok: LayerVerdict = {layer: "vm", check: "colima running", ok: true, detail: "up", hint: ""}
let down: LayerVerdict = {layer: "brain", check: "serve /health ok (8765)", ok: false, detail: "connection refused", hint: "kickstart"}
let downB: LayerVerdict = {layer: "rag", check: "hybrid query with citations", ok: false, detail: "psql down", hint: "index"}

# A first failed pass: a silent candidate — one measurement is not a state.
let first: TransitionRow = (transitions [] [] [$ok $down])
assert equal $first.downs []
assert equal $first.ups []
assert equal $first.nowDown []
assert equal $first.seen ["brain"]
assert equal $first.bad [{layer: "brain", check: "serve /health ok (8765)", ok: false, detail: "connection refused", hint: "kickstart"}]

# The SAME failure on the next pass confirms it: now it is DOWN and it speaks.
let confirmed: TransitionRow = (transitions [] ["brain"] [$ok $down])
assert equal ($confirmed.downs | get layer) ["brain"]
assert equal $confirmed.nowDown ["brain"]
assert equal $confirmed.seen []
assert equal $confirmed.ups []

# A single-pass flap (fail, then green) produces NO message at all.
let flap: TransitionRow = (transitions [] ["brain"] [$ok])
assert equal $flap.downs []
assert equal $flap.ups []
assert equal $flap.nowDown []
assert equal $flap.seen []

# The same failure again while confirmed: NO alert (alert fatigue is the law).
let steady: TransitionRow = (transitions ["brain"] [] [$ok $down])
assert equal ($steady.downs | length) 0 "a persisting failure is not re-announced"
assert equal ($steady.ups | length) 0
assert equal $steady.nowDown ["brain"]
assert equal $steady.seen []

# Recovery: the layer that left the down set is the only up.
let healed: TransitionRow = (transitions ["brain" "rag"] [] [$ok $down])
assert equal ($healed.downs | length) 0
assert equal $healed.ups ["rag"] "only the recovered layer is announced"
assert equal $healed.nowDown ["brain"]

# A new failure arriving at once is a candidate, not a down; the recovered layer speaks.
let mixed: TransitionRow = (transitions ["brain" "vm"] [] [$down $downB])
assert equal ($mixed.downs | length) 0 "brain was already down, rag is a first failed pass"
assert equal $mixed.seen ["rag"]
assert equal $mixed.ups ["vm"]
assert equal $mixed.nowDown ["brain"]

# ...and on the NEXT pass the same new failure is confirmed and speaks.
let mixedConfirmed: TransitionRow = (transitions ["brain" "vm"] ["rag"] [$down $downB])
assert equal ($mixedConfirmed.downs | get layer) ["rag"]
assert equal $mixedConfirmed.nowDown ["brain" "rag"]
assert equal $mixedConfirmed.seen []
assert equal $mixedConfirmed.ups ["vm"]

print "brain-sentinel ok — detail normalized once, two failed passes make a down, recovery speaks"
exit 0
