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

let suite: SuiteAnswer = (open evals/suites/production-recall.json)
let targets: Targets = ($suite.cases | each {|case|
    let alternates: UriList = ($case.alternateUris? | default [])
    ($alternates | prepend $case.uri) | each {|path|
        {id: $case.id, uri: $path, needles: $case.needles, alternate: ($path != $case.uri)}
    }
} | flatten)
let audit: AuditRows = ($targets | each {|target|
    let exists: Flag = ($target.uri | path exists)
    let text: Text = if $exists { open --raw $target.uri } else { '' }
    let missing: NeedleList = ($target.needles | where {|needle|
        not (($text | str lowercase) | str contains ($needle | str lowercase))
    })
    {
        id: $target.id
        uri: $target.uri
        alternate: $target.alternate
        exists: $exists
        missing: ($missing | str join ', ')
    }
})
let failed: AuditRows = ($audit | where {|row| (not $row.exists) or ($row.missing | is-not-empty)})
if ($failed | is-empty) {
    let alternate: Count = ($audit | where alternate | length)
    print $"production-recall audit: ($suite.cases | length)/($suite.cases | length) cases · ($audit | length) expectations · alternate ($alternate) · all own their needles"
} else {
    $failed | table -e
    exit 1
}
