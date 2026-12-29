#!/usr/bin/env nu

# Exports the full detail JSON of the three stored production-recall runs as
# report files the existing failure-atlas.nu consumes. Read-only on the DB.
# Each step logs what it is doing.

const DIR: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const CONTAINER: string = "agent-brain-pg"
const DB: string = "agent_brain_go_qwen"
const DB_USER: string = "brain"

type RunExport = record<startedAt: string, file: string>

def main []: nothing -> nothing {
    let exports: list<RunExport> = [
        {startedAt: "2026-12-04 00:48:30.744512+00", file: "atlas-report1.json"}
        {startedAt: "2026-12-04 00:56:29.521086+00", file: "atlas-report2.json"}
        {startedAt: "2026-12-04 01:06:40.878724+00", file: "atlas-report3.json"}
    ]
    for run in $exports {
        print $"[export] ($run.startedAt) -> ($run.file)"
        let sql: string = "select detail from eval_runs where suite='production-recall' and started_at='" + $run.startedAt + "';"
        let raw: string = (^docker exec $CONTAINER psql -U $DB_USER -d $DB -At -c $sql | str trim)
        if $raw == "" {
            error make {msg: $"no detail for ($run.startedAt)"}
        }
        $raw | save --force ($DIR | path join $run.file)
        print $"      saved \((open --raw ($DIR | path join $run.file) | str length)) bytes"
    }
}
