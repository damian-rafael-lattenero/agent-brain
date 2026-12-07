# lora-data-pass-run.nu unit — the v2 split law as pure classifiers: an EMPTY
# extraction owns none of the four sections, a POSITIVE owns at least one (so
# they partition), and the hold-out is every 10th POSITIVE by 0-based seat.
# kind: unit
use std/assert
use ../lora-data-pass-run.nu [empty-payload? positive-payload? holdout-seat]

type Flag = bool
type Seat = int
# boundary: literal extraction payloads stand in for the dataset's untrusted JSON.
type AssistantPayload = any
type Payloads = list<AssistantPayload>
type Seats = list<Seat>

let emptyExtraction: AssistantPayload = {facts: [], decisions: [], preferences: [], summary: "  "}
assert (empty-payload? $emptyExtraction) "all four sections empty is the EMPTY pair"
assert (not (positive-payload? $emptyExtraction)) "an EMPTY pair is not a positive"

let factsOnly: AssistantPayload = {facts: ["uses corretto 25"], decisions: [], preferences: [], summary: ""}
assert (not (empty-payload? $factsOnly)) "one non-empty section is enough to leave EMPTY"
assert (positive-payload? $factsOnly) "one non-empty section makes it a positive"

let summaryOnly: AssistantPayload = {facts: [], decisions: [], preferences: [], summary: "one line"}
assert (positive-payload? $summaryOnly) "a summary alone is a positive"
assert (not (empty-payload? $summaryOnly))

# The partition law: never both, never neither.
let payloads: Payloads = [$emptyExtraction $factsOnly $summaryOnly]
assert (($payloads | all {|p| (empty-payload? $p) != (positive-payload? $p) })) "EMPTY and POSITIVE partition every row"

assert (holdout-seat 0) "seat 0 is a hold-out"
assert (holdout-seat 10) "every 10th seat after that"
assert (holdout-seat 20)
assert (not (holdout-seat 1))
assert (not (holdout-seat 9))
assert (not (holdout-seat 11))
assert (not (holdout-seat 99))
assert (holdout-seat 100)

let seats: Seats = (seq 0 24)
let held: Seats = ($seats | where {|n| holdout-seat $n })
assert equal $held [0 10 20] "25 positives hold out exactly three"

print "lora-data-pass-run ok — EMPTY/POSITIVE partition, every 10th positive held out"
exit 0
