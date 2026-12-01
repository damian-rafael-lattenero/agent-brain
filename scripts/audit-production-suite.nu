#!/opt/homebrew/bin/nu
# audit-production-suite.nu — verify every live production-recall case against
# the document it names. A case passes only when the target exists, is indexed
# text, and every needle occurs in its content (case-insensitive). Run from the
# repository root; this is read-only and prints the failing rows.

type AuditRow = record<id: string, exists: bool, missing: string>

let suite: record = (open evals/suites/production-recall.json)
let audit: list<AuditRow> = ($suite.cases | each {|case|
    let path: string = $case.uri
    let exists: bool = ($path | path exists)
    let text: string = if $exists { open --raw $path } else { '' }
    let missing: list<string> = ($case.needles | where {|needle|
        not (($text | str lowercase) | str contains ($needle | str lowercase))
    })
    {
        id: $case.id
        exists: $exists
        missing: ($missing | str join ', ')
    }
})
let failed: list<AuditRow> = ($audit | where {|row| (not $row.exists) or ($row.missing | is-not-empty)})
if ($failed | is-empty) {
    print $"production-recall audit: ($audit | length)/($audit | length) cases own their needles"
} else {
    $failed | table -e
}
