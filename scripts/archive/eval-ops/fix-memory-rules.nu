#!/usr/bin/env nu

# Corrects a memory row whose text was clipped by the 300-char save cap.
# The rule itself is unchanged; only the truncated tail is restored.
# Every step logs what it is doing so a failure is debuggable from the output.

const CONTAINER: string = "agent-brain-pg"
const DB: string = "agent_brain_go_qwen"
const DB_USER: string = "brain"
const ROW_ID: int = 1809
const MAX_ITEM_CHARS: int = 300
const BACKUP_DIR: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"

type BackedUpRow = record<id: int, contentLength: int>
type BackupProjection = record<id: int, content: int>
type WrittenRow = record<id: int, contentLength: int, content: string>

def psql [sql: string]: nothing -> string {
    ^docker exec $CONTAINER psql -U $DB_USER -d $DB -At -c $sql | str trim
}

def main []: nothing -> nothing {
    print $"[1/5] reading memory ($ROW_ID) before the fix"
    let selectSql: string = "select id || '|' || length(content) || '|' || kind from memories where id = " + ($ROW_ID | into string)
    let before: string = (psql $selectSql)
    if $before == "" {
        error make {msg: $"memory ($ROW_ID) does not exist"}
    }
    print $"      before: ($before)"

    print "[2/5] backing up the row to JSON"
    let backupPath: path = ($BACKUP_DIR | path join $"memory-($ROW_ID)-backup.json")
    if ($backupPath | path exists) {
        print $"      backup already present, keeping it: ($backupPath)"
    } else {
        psql ("select row_to_json(m) from memories m where id = " + ($ROW_ID | into string)) | save --force $backupPath
    }
    let backed: BackupProjection = (
        open --raw $backupPath
            | from json
            | select id content
            | update content {|row| $row.content | str length }
    )
    let backup: BackedUpRow = {id: ($backed.id | into int), contentLength: ($backed.content | into int)}
    if $backup.id != $ROW_ID {
        error make {msg: $"backup row id mismatch: ($backup.id)"}
    }
    print $"      backup: ($backupPath) \((open --raw $backupPath | str length)) bytes, contentLength=($backup.contentLength)"

    print "[3/5] writing the complete rule text"
    let content: string = 'Never use unbounded types: no bare `any`, no unparameterized `record`. In Nushell use a precise `record<name: string, count: int>` or a named type alias; the same rule applies in Kotlin and every other language.'
    if ($content | str length) >= $MAX_ITEM_CHARS {
        error make {msg: $"replacement is ($content | str length) chars, at or above the ($MAX_ITEM_CHARS) cap"}
    }
    let updateSql: string = (
        "update memories set content = '" + $content + "' where id = " + ($ROW_ID | into string) + " returning id"
    )
    let updated: string = (psql $updateSql)
    if ($updated | lines | first) != ($ROW_ID | into string) {
        error make {msg: $"update affected '($updated)', expected ($ROW_ID)"}
    }

    print "[4/5] reading the row back"
    let raw: string = (
        psql ("select id || E'\\t' || length(content) || E'\\t' || content from memories where id = " + ($ROW_ID | into string))
    )
    let parts: list<string> = ($raw | split row "\t")
    let written: WrittenRow = {
        id: ($parts | get 0 | into int),
        contentLength: ($parts | get 1 | into int),
        content: ($parts | skip 2 | str join "\t"),
    }
    print $"      after: id=($written.id) contentLength=($written.contentLength)"

    print "[5/5] checking the fix is complete and bounded"
    let checks: list<bool> = [
        ($written.id == $ROW_ID)
        ($written.content == $content)
        ($written.contentLength <= $MAX_ITEM_CHARS)
        (not ($written.content | str ends-with " and e"))
    ]
    let ok: bool = ($checks | all {|check| $check })
    print $"      checks=($checks | to json) ok=($ok)"
    if not $ok {
        error make {msg: "the memory row was not corrected as expected"}
    }
}
