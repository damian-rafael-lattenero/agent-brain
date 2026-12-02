#!/opt/homebrew/bin/nu
# audit-production-suite.nu — verify every live production-recall expectation
# against the document it names. Canonical and alternate URIs must exist, be
# indexed text, and contain every needle (case-insensitive). Read-only; run
# from the repository root. It prints every failing row.

type Target = record<id: string, uri: string, needles: list<string>, alternate: bool>
type AuditRow = record<id: string, uri: string, alternate: bool, exists: bool, missing: string>

let suite: record = (open evals/suites/production-recall.json)
let targets: list<Target> = ($suite.cases | each {|case|
    let alternates: list<string> = ($case.alternateUris? | default [])
    ($alternates | prepend $case.uri) | each {|path|
        {id: $case.id, uri: $path, needles: $case.needles, alternate: ($path != $case.uri)}
    }
} | flatten)
let audit: list<AuditRow> = ($targets | each {|target|
    let exists: bool = ($target.uri | path exists)
    let text: string = if $exists { open --raw $target.uri } else { '' }
    let missing: list<string> = ($target.needles | where {|needle|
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
let failed: list<AuditRow> = ($audit | where {|row| (not $row.exists) or ($row.missing | is-not-empty)})
if ($failed | is-empty) {
    let alternate: int = ($audit | where alternate | length)
    print $"production-recall audit: ($suite.cases | length)/($suite.cases | length) cases · ($audit | length) expectations · alternate ($alternate) · all own their needles"
} else {
    $failed | table -e
    exit 1
}
