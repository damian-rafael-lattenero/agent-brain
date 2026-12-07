# sqldelight-fork-watch.nu unit — the drift decision, parsed without the
# network: the fork's base comes from VERSION_NAME= (brainN suffix dropped),
# the upstream tag loses its v, and drift is exactly "upstream != base".
# kind: unit
use std/assert
use ../sqldelight-fork-watch.nu [strip-tag version-line version-base drift?]

type PropsText = string
type LineText = string
type TagText = string
type Flag = bool

let props: PropsText = "# sqlite dialect properties
GROUP=app.cash.sqldelight
VERSION_NAME=2.4.1-brain2
POM_ARTIFACT_ID=dialect-postgresql"

let line: LineText = (version-line $props)
assert equal $line "VERSION_NAME=2.4.1-brain2" "the VERSION_NAME line is the fork's base"

let base: TagText = (version-base $line)
assert equal $base "2.4.1" "the brainN fork suffix is not part of the version"

assert equal (version-base "VERSION_NAME=2.5.0") "2.5.0" "an unforked release keeps its version"

assert equal (strip-tag "v2.4.1") "2.4.1" "the release tag's leading v is dropped"
assert equal (strip-tag "2.4.1") "2.4.1" "a tag without v is unchanged"

assert (not (drift? "2.4.1" $base)) "the latest release against the same base is current"
assert (drift? "2.5.0" $base) "an upstream release past the base is drift"
assert (not (drift? "2.4.1" "2.4.1")) "equal tags are current"

print "sqldelight-fork-watch ok — VERSION_NAME parse, v-strip, drift decision"
exit 0
