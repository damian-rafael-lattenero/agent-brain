# brain-sentinel.nu unit — the two pure laws of the watcher:
# normalize-detail collapses an untrusted detail shape ONCE (string, list,
# anything else), and transitions fires alerts on CHANGES only (up->down and
# down->up), never per pass. The sentinel's own main is sourced but never run
# (exit 0 below).
# kind: unit
use std/assert
source ../brain-sentinel.nu

type DetailText = string
type LayerName = string
type LayerNames = list<LayerName>
type LayerVerdict = record<layer: LayerName, check: string, ok: bool, detail: string, hint: string>
type LayerVerdicts = list<LayerVerdict>
type TransitionRow = record<bad: LayerVerdicts, nowDown: LayerNames, downs: LayerVerdicts, ups: LayerNames>

# Detail shapes: string kept, list joined, everything else stringified.
assert equal (normalize-detail "status ok") "status ok"
assert equal (normalize-detail ["mcp down" "plugin stale"]) "mcp down; plugin stale"
assert equal (normalize-detail 7) "7"
assert equal (normalize-detail true) "true"

let ok: LayerVerdict = {layer: "vm", check: "colima running", ok: true, detail: "up", hint: ""}
let down: LayerVerdict = {layer: "brain", check: "serve /health ok (8765)", ok: false, detail: "connection refused", hint: "kickstart"}
let downB: LayerVerdict = {layer: "rag", check: "hybrid query with citations", ok: false, detail: "psql down", hint: "index"}

# A first pass: every down row is a new down.
let first: TransitionRow = (transitions [] [$ok $down])
assert equal ($first.downs | get layer) ["brain"]
assert equal $first.ups []
assert equal $first.nowDown ["brain"]
assert equal $first.bad [{layer: "brain", check: "serve /health ok (8765)", ok: false, detail: "connection refused", hint: "kickstart"}]

# The same failure again: NO alert (alert fatigue is the law).
let steady: TransitionRow = (transitions ["brain"] [$ok $down])
assert equal ($steady.downs | length) 0 "a persisting failure is not re-announced"
assert equal ($steady.ups | length) 0

# Recovery: the layer that left the down set is the only up.
let healed: TransitionRow = (transitions ["brain" "rag"] [$ok $down])
assert equal ($healed.downs | length) 0
assert equal $healed.ups ["rag"] "only the recovered layer is announced"
assert equal $healed.nowDown ["brain"]

# A second failure arriving at once: only the NEW down and the recovered layer speak.
let mixed: TransitionRow = (transitions ["brain" "vm"] [$down $downB])
assert equal ($mixed.downs | get layer) ["rag"] "brain was already down, rag is the news"
assert equal $mixed.ups ["vm"]
assert equal $mixed.nowDown ["brain" "rag"]

print "brain-sentinel ok — detail normalized once, transitions only"
exit 0
