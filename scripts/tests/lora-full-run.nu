# lora-full-run.nu unit — the time-ordered split and the chat rewrap: the LAST
# hold-out fraction (at least one pair) is valid/test, the rest is train, the
# two sides always add up to the dataset, and every row becomes the three
# chat messages system/user/assistant in that order.
# kind: unit
use std/assert
use ../lora-full-run.nu [split-counts chat-line]

type Count = int
type HoldoutFraction = float
type HoldoutCount = int
type DataSplit = record<pairs: Count, train: Count, holdout: HoldoutCount>
type ChatLine = string
# boundary: a literal dataset row stands in for the JSONL's untrusted row.
type DatasetRow = any

let ten: DataSplit = (split-counts 10 0.1)
assert equal $ten.holdout 1
assert equal $ten.train 9
assert equal $ten.pairs 10

let big: DataSplit = (split-counts 892 0.1)
assert equal $big.holdout 89 "a 10% hold-out is floored"
assert equal $big.train 803 "the rest of the dataset is train"

let tiny: DataSplit = (split-counts 3 0.1)
assert equal $tiny.holdout 1 "a small dataset keeps at least one hold-out pair"
assert equal $tiny.train 2

let one: DataSplit = (split-counts 1 0.1)
assert equal $one.holdout 1
assert equal $one.train 0

let five: DataSplit = (split-counts 5 0.1)
assert equal $five.holdout 1 "the floor is 1, never 0"
assert equal $five.train 4

let hundred: DataSplit = (split-counts 100 0.1)
assert equal $hundred.holdout 10
assert equal (($hundred.train + $hundred.holdout)) $hundred.pairs "train + holdout is the whole dataset"

let row: DatasetRow = {system: "You extract facts.", user: "I use Corretto 25.", assistant: '{"facts":["corretto 25"]}'}
let line: ChatLine = (chat-line $row)
let parsed = ($line | from json)
assert equal ($parsed.messages | length) 3 "one row becomes three chat messages"
assert equal ($parsed.messages | get role) ["system" "user" "assistant"] "the roles keep their order"
assert equal ($parsed.messages | get content) ["You extract facts." "I use Corretto 25." '{"facts":["corretto 25"]}'] "the contents ride unchanged"

print "lora-full-run ok — floored hold-out (min 1), train+holdout=pairs, three chat messages"
exit 0
