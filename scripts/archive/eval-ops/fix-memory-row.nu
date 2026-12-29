#!/usr/bin/env nu

# Corrects one memory row's stored text in place, with a backup first, because
# the memory API has no update endpoint and a near-duplicate save would merge
# into the old text instead of replacing it. Read-only on everything else.
# Every step logs what it is doing so a failure is debuggable from the output.

const CONTAINER: string = "agent-brain-pg"
const DB: string = "agent_brain_go_qwen"
const DB_USER: string = "brain"
const MAX_ITEM_CHARS: int = 300
const BACKUP_DIR: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"

type WrittenRow = record<id: int, contentLength: int, content: string>

def psql [sql: string]: nothing -> string {
    ^docker exec $CONTAINER psql -U $DB_USER -d $DB -At -c $sql | str trim
}

def main [rowId: int, content: string]: nothing -> nothing {
    print $"[1/5] reading memory ($rowId) before the fix"
    let before: string = (psql ("select id || '|' || length(content) || '|' || kind from memories where id = " + ($rowId | into string)))
    if $before == "" {
        error make {msg: $"memory ($rowId) does not exist"}
    }
    print $"      before: ($before)"

    print "[2/5] backing up the row to JSON"
    let backupPath: path = ($BACKUP_DIR | path join $"memory-($rowId)-backup.json")
    if ($backupPath | path exists) {
        print $"      backup already present, keeping it: ($backupPath)"
    } else {
        psql ("select row_to_json(m) from memories m where id = " + ($rowId | into string)) | save --force $backupPath
    }

    print "[3/5] writing the corrected text"
    if ($content | str length) >= $MAX_ITEM_CHARS {
        error make {msg: $"replacement is ($content | str length) chars, at or above the ($MAX_ITEM_CHARS) cap"}
    }
    let escaped: string = ($content | str replace --all "'" "''")
    let updateSql: string = (
        "update memories set content = '" + $escaped + "' where id = " + ($rowId | into string) + " returning id"
    )
    let updated: string = (psql $updateSql)
    if ($updated | lines | first) != ($rowId | into string) {
        error make {msg: $"update affected '($updated)', expected ($rowId)"}
    }

    print "[4/5] reading the row back"
    let raw: string = (
        psql ("select id || E'\\t' || length(content) || E'\\t' || content from memories where id = " + ($rowId | into string))
    )
    let parts: list<string> = ($raw | split row "\t")
    let written: WrittenRow = {
        id: ($parts | get 0 | into int),
        contentLength: ($parts | get 1 | into int),
        content: ($parts | skip 2 | str join "\t"),
    }
    print $"      after: id=($written.id) contentLength=($written.contentLength)"

    print "[5/5] checking the fix"
    let checks: list<bool> = [
        ($written.id == $rowId)
        ($written.content == $content)
        ($written.contentLength <= $MAX_ITEM_CHARS)
    ]
    let ok: bool = ($checks | all {|check| $check })
    print $"      checks=($checks | to json) ok=($ok)"
    if not $ok {
        error make {msg: "the memory row was not corrected as expected"}
    }
}
