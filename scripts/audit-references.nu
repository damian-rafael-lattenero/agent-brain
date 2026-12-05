#!/opt/homebrew/bin/nu
# audit-references.nu — read-only exact-reference audit. It never edits a KB.
# Usage: nu scripts/audit-references.nu --root PATH --stale TEXT --current TEXT
# Exit 1 means stale references remain or the canonical reference is absent.

type ProcessResult = record<exit_code: int, stdout: string, stderr: string>
type RgPath = string
type RgLines = string
type RgLineNumber = int
type ReferenceMatch = record<path: RgPath, line: RgLineNumber, text: RgLines>
type AuditReport = record<root: string, stale: string, current: string, stale_count: int, current_count: int, stale_matches: list<ReferenceMatch>, current_matches: list<ReferenceMatch>, ok: bool>

# Pure boundary parser: raw JSON stays unnamed; only flat domain values escape.
def parse-matches [stdout: string]: nothing -> list<ReferenceMatch> {
    $stdout
    | lines
    | where {|line| $line | str contains '"type":"match"' }
    | each {|line| $line | from json | get data }
    | each {|data|
        {
            path: $data.path.text
            line: $data.line_number
            text: ($data.lines.text | str trim)
        }
    }
}

# The only search effect. rg 1 is an honest empty result; any other failure is loud.
def references [root: string, pattern: string]: nothing -> list<ReferenceMatch> {
    let result: ProcessResult = (^rg --json --fixed-strings -- $pattern $root | complete)
    if $result.exit_code not-in [0, 1] {
        error make {msg: $"reference audit: rg failed for ($root): ($result.stderr)"}
    }
    if $result.exit_code == 1 {
        let empty: list<ReferenceMatch> = []
        return $empty
    }
    parse-matches $result.stdout
}

def build-report [
    root: string
    stale: string
    current: string
    staleMatches: list<ReferenceMatch>
    currentMatches: list<ReferenceMatch>
]: nothing -> AuditReport {
    {
        root: $root
        stale: $stale
        current: $current
        stale_count: ($staleMatches | length)
        current_count: ($currentMatches | length)
        stale_matches: $staleMatches
        current_matches: $currentMatches
        ok: (($staleMatches | is-empty) and ($currentMatches | is-not-empty))
    }
}

def audit [root: string, stale: string, current: string]: nothing -> AuditReport {
    let staleMatches: list<ReferenceMatch> = (references $root $stale)
    let currentMatches: list<ReferenceMatch> = (references $root $current)
    build-report $root $stale $current $staleMatches $currentMatches
}

def main [--root: string, --stale: string, --current: string]: nothing -> nothing {
    let report: AuditReport = (audit $root $stale $current)
    print ($report | to json --indent 2)
    if not $report.ok { exit 1 }
}
