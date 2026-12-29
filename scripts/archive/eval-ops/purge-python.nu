#!/Users/lattenero/.local/bin/nu-nightly
# One-shot purge: remove every Python document from the live RAG index, after
# the Doc2Query reindex has finished (its own legs would re-add them before).
# The completion event is the reindex result file, never a sleep. Documents
# cascade to chunks; the purged URIs are kept as a receipt.
const DB: string = "agent_brain_go_qwen"
const DOCKER: string = "/opt/homebrew/bin/docker"
const RESULT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/questions-reindex-result.json"
const RECEIPT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/python-purged-uris.json"

def psql [sql: string]: nothing -> string {
    (^$DOCKER exec agent-brain-pg psql -U brain -d $DB -t -A -c $sql | str trim)
}

def counts []: nothing -> record<documents: int, python: int> {
    let cells: list<int> = (psql "SELECT (SELECT count(*) FROM documents), (SELECT count(*) FROM documents WHERE uri LIKE '%.py');" | split row '|' | each {|cell| $cell | into int })
    {documents: ($cells | get 0), python: ($cells | get 1)}
}

def main []: nothing -> nothing {
    if not ($RESULT | path exists) {
        error make {msg: "reindex still running: the completion result file is absent"}
    }
    let before: record = (counts)
    let uris: list<string> = (psql "SELECT uri FROM documents WHERE uri LIKE '%.py' ORDER BY uri;" | lines | where {|line| not ($line | is-empty) })
    {
        purgedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")
        documents: $before.documents
        pythonDocuments: $before.python
        uris: $uris
    } | to json | save --force $RECEIPT
    psql "DELETE FROM documents WHERE uri LIKE '%.py';" | ignore
    let after: record = (counts)
    print $"purged ($before.python) python documents · ($before.documents) -> ($after.documents) documents · python left: ($after.python)"
    if $after.python != 0 { error make {msg: "python documents remain"} }
}
