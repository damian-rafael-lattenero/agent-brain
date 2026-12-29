#!/usr/bin/env nu

const ROOT: path = "/Users/lattenero/Projects"
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/intent-concepts.json"

type SourceAudit = record<id: string, uri: string, exists: bool, owns: bool>

def main []: nothing -> nothing {
    let suite: record = (open $SUITE)
    let audits: list<SourceAudit> = ($suite.cases | each {|case|
        ([$case.uri] ++ ($case.alternateUris? | default [])) | each {|uri|
            let relative: string = ($uri | str substring 1..)
            let path: path = ($ROOT | path join $relative)
            let exists: bool = ($path | path exists)
            let content: string = (if $exists { open --raw $path | str lowercase } else { "" })
            let owns: bool = ($case.needles | any {|needle| $content | str contains ($needle | str lowercase) })
            {id: $case.id, uri: $uri, exists: $exists, owns: $owns}
        }
    } | flatten)
    let bad: list<SourceAudit> = ($audits | where {|row| not $row.exists or not $row.owns })
    print $"cases: ($suite.cases | length) · sources: ($audits | length) · failures: ($bad | length)"
    if ($bad | is-empty) {
        print "Every expected source exists and owns at least one answer needle."
    } else {
        print ($bad | table)
    }
}
