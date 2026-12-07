# serve-brain.nu unit — the API-key relay: the file is trimmed once, and a
# blank file denotes UNSET, never an empty key (an empty key would make the
# remote embedder construct broken while the optional legs look configured).
# kind: unit
use std/assert
use ../serve-brain.nu [key-relay]

type ApiKey = string
type SetFlag = bool
type Relay = record<set: SetFlag, key: ApiKey>

let present: Relay = (key-relay "4831-abc-OPENCODE\n")
assert $present.set "a real key is set"
assert equal $present.key "4831-abc-OPENCODE" "the trailing newline is trimmed"

let padded: Relay = (key-relay "   spacer-key  ")
assert equal $padded.key "spacer-key" "surrounding whitespace is trimmed"

let empty: Relay = (key-relay "")
assert (not $empty.set) "an empty file leaves the variables unset"
assert equal $empty.key ""

let blank: Relay = (key-relay "  \n\t\n")
assert (not $blank.set) "a whitespace-only file leaves the variables unset"

print "serve-brain ok — trimmed once, blank means unset"
exit 0
