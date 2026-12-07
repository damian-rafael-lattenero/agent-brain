#!/opt/homebrew/bin/nu
# audit-production-suite.nu — verify every live production-recall expectation
# against the document it names. Canonical and alternate URIs must exist, be
# indexed text, and contain every needle (case-insensitive). Read-only; run
# from the repository root. It prints every failing row.
#
# aliases: strict

export type Text = string
export type Flag = bool
export type Count = int
export type Target = record<id: string, uri: string, needles: list<string>, alternate: bool>
export type AuditRow = record<id: string, uri: string, alternate: bool, exists: bool, missing: string>
export type Targets = list<Target>
export type AuditRows = list<AuditRow>
export type UriList = list<string>
export type NeedleList = list<string>

# boundary: the curated suite file is JSON; id, uri, needles and alternateUris are read.
export type SuiteAnswer = any

# boundary: one suite case is that same untrusted JSON, one level down.
export type CaseRow = any
export type CaseRows = list<CaseRow>

# The case × (canonical + alternates) expansion: the canonical uri first with
# alternate=false, then every curated alternate in its order.
export def expand-targets [cases: CaseRows]: nothing -> Targets {
    $cases | each {|case|
        let alternates: UriList = ($case.alternateUris? | default [])
        ($alternates | prepend $case.uri) | each {|path|
            {id: $case.id, uri: $path, needles: $case.needles, alternate: ($path != $case.uri)}
        }
    } | flatten
}

# The needles a document does NOT own (case-insensitive, needle order kept).
export def missing-needles [text: Text, needles: NeedleList]: nothing -> NeedleList {
    let haystack: Text = ($text | str lowercase)
    $needles | where {|needle| not ($haystack | str contains ($needle | str lowercase)) }
}

# One target's row: whether the document exists, and the needles it fails to own.
export def audit-target [target: Target]: nothing -> AuditRow {
    let exists: Flag = ($target.uri | path exists)
    let text: Text = if $exists { open --raw $target.uri } else { '' }
    {
        id: $target.id
        uri: $target.uri
        alternate: $target.alternate
        exists: $exists
        missing: ((missing-needles $text $target.needles) | str join ', ')
    }
}

# The rows that fail: an absent document, or a needle it does not own.
export def failed-rows [rows: AuditRows]: nothing -> AuditRows {
    $rows | where {|row| (not $row.exists) or ($row.missing | is-not-empty)}
}

# The green summary: every case, every expectation, the alternates counted.
export def summary-line [caseCount: Count, rows: AuditRows]: nothing -> Text {
    let alternate: Count = ($rows | where alternate | length)
    $"production-recall audit: ($caseCount)/($caseCount) cases · ($rows | length) expectations · alternate ($alternate) · all own their needles"
}

def main []: nothing -> nothing {
    let suite: SuiteAnswer = (open evals/suites/production-recall.json)
    let targets: Targets = (expand-targets $suite.cases)
    let audit: AuditRows = ($targets | each {|target| audit-target $target })
    let failed: AuditRows = (failed-rows $audit)
    if ($failed | is-empty) {
        print (summary-line ($suite.cases | length) $audit)
    } else {
        $failed | table -e
        exit 1
    }
}
