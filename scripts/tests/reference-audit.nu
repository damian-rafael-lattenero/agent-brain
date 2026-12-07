#!/opt/homebrew/bin/nu
# Semantic laws for audit-references.nu: parse rg once, preserve locations,
# and require both zero stale matches and at least one canonical match.
# kind: unit
use std/assert
source /Users/lattenero/Projects/agent-brain/scripts/audit-references.nu

type RgJsonText = string
type MatchRows = list<ReferenceMatch>

let rgJson: RgJsonText = '{"type":"match","data":{"path":{"text":"/tmp/adr.md"},"lines":{"text":"qwen2.5:1.5b\n"},"line_number":37,"absolute_offset":120,"submatches":[]}}'
let parsed: MatchRows = (parse-matches $rgJson)
assert equal $parsed [{path: "/tmp/adr.md", line: 37, text: "qwen2.5:1.5b"}]

let noMatches: MatchRows = []
let current: MatchRows = [{path: "/tmp/adr.md", line: 39, text: "deepseek-v4.1-flash"}]
let dirty: AuditReport = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $parsed $current)
assert equal $dirty.stale_count 1
assert equal $dirty.current_count 1
assert (not $dirty.ok)

let clean: AuditReport = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $noMatches $current)
assert $clean.ok
let missingCurrent: AuditReport = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $noMatches $noMatches)
assert (not $missingCurrent.ok)

print "audit-references semantics ok — parse, location, dirty, clean, missing-current"
exit 0
