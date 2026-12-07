# backup-pg.nu unit — the insurance's pure laws: a dump lives at
# <dir>/<db>-<stamp>.dump, an empty dump is refused (never rotated over), the
# restore drill tolerates growth but not a single lost row, and a table's
# pre-dump count comes from the sampled rows.
# kind: unit
use std/assert
use ../backup-pg.nu [dump-path dump-usable lost-rows pre-dump-count]

type OutDir = path
type DbName = string
type Stamp = string
type DumpPath = string
type Size = int
type Count = int
type TableName = string
type TableCount = record<table: TableName, count: Count>
type TableCounts = list<TableCount>

let dest: DumpPath = (dump-path "/Users/lattenero/Backups/pg" "agent_brain" "20261206-034000")
assert equal $dest "/Users/lattenero/Backups/pg/agent_brain-20261206-034000.dump"

let other: DumpPath = (dump-path "/tmp/pg" "whatsdigest" "20261206-034000")
assert equal $other "/tmp/pg/whatsdigest-20261206-034000.dump"

assert (dump-usable 4096) "a dump with bytes is usable"
assert (dump-usable 1) "one byte is still non-empty"
assert (not (dump-usable 0)) "an empty dump is not a backup"
assert (not (dump-usable (-5))) "a negative size is not a backup"

assert (lost-rows 5 6) "fewer rows restored than pre-dump is a lost row"
assert (not (lost-rows 6 6)) "equality keeps every row"
assert (not (lost-rows 900 892)) "growth while the dump ran is not a loss"

let before: TableCounts = [
    {table: "memories", count: 1200}
    {table: "documents", count: 340}
    {table: "eval_runs", count: 96}
]
assert equal (pre-dump-count $before "memories") 1200
assert equal (pre-dump-count $before "documents") 340
assert equal (pre-dump-count $before "eval_runs") 96
assert (try { pre-dump-count $before "no_such_table" | ignore; false } catch { true }) "an unsampled table is an error, never a silent zero"

print "backup-pg ok — dump path, empty refusal, no lost rows, sampled counts"
exit 0
