# lora-gate.nu unit — the gate's verdict table and its per-case line: only a
# 6/6 matches the incumbent seat, and a case line carries its failure text or
# "-" when the case passed.
# kind: unit
use std/assert
use ../lora-gate.nu [gate-verdict case-line]

type VerdictText = string
type CaseLine = string
# boundary: a local fixture stands in for the eval CLI's untrusted case JSON.
type CaseRow = any

assert equal (gate-verdict 6) "6/6 — MATCHES the incumbent"
assert equal (gate-verdict 5) "less than deepseek 6/6 — the seat does not move"
assert equal (gate-verdict 0) "less than deepseek 6/6 — the seat does not move"

let passing: CaseRow = {id: "extraction-core-01", ok: true, failure: null}
let failing: CaseRow = {id: "extraction-core-04", ok: false, failure: "needle 'advisory lock' absent"}

let okLine: CaseLine = (case-line $passing)
assert equal $okLine "extraction-core-01: ok=true fail=-"
let failLine: CaseLine = (case-line $failing)
assert equal $failLine "extraction-core-04: ok=false fail=needle 'advisory lock' absent"

print "lora-gate ok — 6/6 is the only match, case lines keep the failure or '-'"
exit 0
