# audit-references.nu unit — the report's laws: rg's JSON is parsed once into
# flat {path, line, text} rows (non-match lines skipped, text trimmed), and a
# report is ok only with ZERO stale matches AND at least one canonical match.
# kind: unit
use std/assert
source ../audit-references.nu

type RgJsonText = string
type MatchRows = list<ReferenceMatch>
type Report = record<root: string, stale: string, current: string, stale_count: int, current_count: int, stale_matches: MatchRows, current_matches: MatchRows, ok: bool>

let rgJson: RgJsonText = '{"type":"begin","data":{"path":{"text":"/tmp/adr.md"}}}
{"type":"match","data":{"path":{"text":"/tmp/adr.md"},"lines":{"text":"qwen2.5:1.5b\n"},"line_number":37,"absolute_offset":120,"submatches":[]}}
{"type":"match","data":{"path":{"text":"/tmp/book.md"},"lines":{"text":"  qwen2.5:1.5b  \n"},"line_number":8,"absolute_offset":12,"submatches":[]}}
{"type":"summary","data":{"elapsed_total":{"secs":0}}}'
let parsed: MatchRows = (parse-matches $rgJson)
assert equal ($parsed | length) 2 "only match rows become findings"
assert equal $parsed.0 {path: "/tmp/adr.md", line: 37, text: "qwen2.5:1.5b"} "path, line and trimmed text survive"
assert equal ($parsed | get 1 | get text) "qwen2.5:1.5b" "surrounding whitespace is trimmed"

let noMatches: MatchRows = []
let current: MatchRows = [{path: "/tmp/adr.md", line: 39, text: "deepseek-v4.1-flash"}]
let dirty: Report = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $parsed $current)
assert equal $dirty.stale_count 2
assert equal $dirty.current_count 1
assert (not $dirty.ok) "a stale match keeps the audit red"

let clean: Report = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $noMatches $current)
assert $clean.ok "zero stale and one canonical is the only green"
assert equal $clean.stale_count 0

let missingCurrent: Report = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $noMatches $noMatches)
assert (not $missingCurrent.ok) "no canonical reference is a red audit, not a vacuous pass"

let bothEmpty: Report = (build-report "/tmp/adr.md" "qwen2.5:1.5b" "deepseek-v4.1-flash" $noMatches $noMatches)
assert equal $bothEmpty.stale_matches [] "an empty search keeps an empty list, never null"
assert equal $bothEmpty.current_matches []

print "audit-references ok — match rows parsed once, green only with zero stale and one canonical"
exit 0
