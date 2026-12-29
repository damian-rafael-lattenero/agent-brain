#!/opt/homebrew/bin/nu
# pg-base-sql-labels.nu — the last Spanish of pg-base: twelve column labels
# inside one-shot diagnostic queries. Each replacement names its file, the
# exact fragment, the new fragment and how many times it must occur — the
# script stops before writing anything if one count is off. Nothing reads
# these labels back: the queries are printed and nothing more. The English
# words avoid SQL's reserved ones (when, rows, time, at).
#
# Usage:
#   nu pg-base-sql-labels.nu /Users/lattenero/Projects/pg-base

type Edit = record<file: string, find: string, put: string, times: int>

def main [repo: path]: nothing -> nothing {
    const SCRIPTS: string = 'scripts'
    const EDITS: list<Edit> = [
        {file: 'diag-locks.nu', find: 'as esperando', put: 'as waiting', times: 1}
        {file: 'sidecar-writers.nu', find: 'end as forma', put: 'end as shape', times: 1}
        {file: 'sync-flow.nu', find: 'as dia,', put: 'as day,', times: 1}
        {file: 'verify-ingest.nu', find: 'as embebido', put: 'as embedded', times: 1}
        {file: 'insert-rate.nu', find: 'as minuto', put: 'as minute', times: 1}
        {file: 'insert-rate.nu', find: "else 'otro' end", put: "else 'other' end", times: 1}
        {file: 'diag-ids.nu', find: 'AS cuando', put: 'AS moment', times: 2}
        {file: 'diag-ids.nu', find: 'AS filas', put: 'AS lines', times: 1}
        {file: 'diag-ids.nu', find: 'AS primera_captura', put: 'AS first_capture', times: 1}
        {file: 'diag-ids.nu', find: 'AS ultima_captura', put: 'AS last_capture', times: 1}
        {file: 'diag-ids.nu', find: 'AS capturado', put: 'AS captured', times: 1}
        {file: 'diag-final.nu', find: 'AS capturado', put: 'AS captured', times: 1}
        {file: 'diag-meta.nu', find: 'AS capturado', put: 'AS captured', times: 1}
    ]
    let root: string = ($repo | path expand | into string)
    # First pass: every count must be exactly as declared, or nothing is written.
    let counted: list<record> = ($EDITS | each {|e|
        let text: string = (open --raw ($root | path join $SCRIPTS $e.file))
        {edit: $e, hits: (($text | split row $e.find | length) - 1)}
    })
    let off: list<record> = ($counted | where {|c| $c.hits != $c.edit.times })
    if ($off | is-not-empty) {
        $off | each {|c| print $"STOP ($c.edit.file): '($c.edit.find)' occurs ($c.hits) times, expected ($c.edit.times)" }
        exit 1
    }
    # Second pass: apply, file by file, all edits of a file together.
    $EDITS | get file | uniq | each {|f|
        let path: string = ($root | path join $SCRIPTS $f)
        let mine: list<Edit> = ($EDITS | where file == $f)
        let text: string = (open --raw $path)
        let after: string = ($mine | reduce --fold $text {|e, acc| $acc | str replace -a $e.find $e.put })
        $after | save --force $path
        print $"($f): ($mine | length) label(s) translated"
    }
}
