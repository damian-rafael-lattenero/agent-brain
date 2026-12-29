#!/usr/bin/env nu
# Replay of the owner's cancelled turns: do cheap, deterministic drift signals
# separate the turns he killed from the ones that succeeded — and how early?
#
# A turn DENOTES the time window (previous seal of its session, this seal];
# a signal DENOTES a predicate on a step prefix; a metric DENOTES how well one
# predicate separates the cancelled turns from the rest of the population.
#
# READ-ONLY. Two sources, joined by session id and time window:
#   1. the daemon log  — one `live view sealed` line per turn (verdict, counts)
#   2. the CLI sqlite  — the tool parts of those sessions (the real steps)
# Prints: match rate, signal x horizon discrimination, cancel-step histogram,
# a sample of cancelled turns for a human read of the cancel cause.

# One tool call of a turn, slimmed from the part row.
type Step = record<t: int, tool: string, status: string, path: string, cmd: string>

# A turn with its real steps: the window (previous seal, this seal].
type Turn = record<sid: string, t0: int, t1: int, reason: string, steps: list<Step>>

# One turn's features: measured facts plus the flags at three horizons.
type Features = record<sid: string, reason: string, n: int, dur_min: float, stalled_min: float, files: int, max_per_file: int, errs: int, edits: int, request: string, reedit_5: bool, sprawl_5: bool, redloop_5: bool, errrate_5: bool, readheavy_5: bool, agent_5: bool, late_5: bool, any_5: bool, reedit_10: bool, sprawl_10: bool, redloop_10: bool, errrate_10: bool, readheavy_10: bool, agent_10: bool, late_10: bool, any_10: bool, reedit_all: bool, sprawl_all: bool, redloop_all: bool, errrate_all: bool, readheavy_all: bool, agent_all: bool, late_all: bool, nocheck_all: bool, any_all: bool>

# The discrimination of one signal at one horizon.
type Metric = record<signal: string, at: string, flagged: int, cancelled_in_flagged: int, precision_pct: float, lift: float, recall_pct: float, coverage_pct: float>

# The flag names, without horizon suffix.
const SIGNALS: list<string> = [reedit sprawl redloop errrate readheavy agent late nocheck]

# The horizons: the first 5 steps, the first 10, the whole turn.
const HORIZONS: list<string> = ['5' '10' 'all']

# The edit-shaped tools (a write to a file).
const EDIT_TOOLS: list<string> = [Edit Write MultiEdit]

# The read-shaped tools (looking without touching).
const READ_TOOLS: list<string> = [Read Glob Grep]

# The cancel-step buckets, each one the upper bound of its range.
type Bucket = record<upto: int, name: string>
const BUCKETS: list<Bucket> = [
    {upto: 5, name: 'a. <=5'}
    {upto: 10, name: 'b. 6-10'}
    {upto: 20, name: 'c. 11-20'}
    {upto: 50, name: 'd. 21-50'}
    {upto: 1000000000, name: 'e. >50'}
]

# A log timestamp (`2026-11-25T18:27:45.535Z`) as epoch milliseconds.
def epoch-ms [ts: string]: nothing -> int {
    $ts | into datetime | format date '%s%3f' | into int
}

# The bucket a step count falls in (the first row whose bound covers it).
def bucket-of [n: int]: nothing -> string {
    $BUCKETS | where upto >= $n | first | get name
}

# The sealed turns of the log, oldest first.
def seals-of [log: string]: nothing -> table {
    open $log --raw | lines
    | where $it =~ 'live view sealed'
    | parse -r '^(?<ts>\S+) .*taskId=(?<sid>\S+) reason=(?<reason>\w+) thought=(?<thought>\d+) tools=(?<tools>\d+)'
    | upsert ts {|row| epoch-ms $row.ts }
    | upsert thought {|row| $row.thought | into int }
    | upsert tools {|row| $row.tools | into int }
    | select sid ts reason tools thought
    | sort-by sid ts
}

# The turns: each seal owns the window (previous seal of its session, this seal].
def turns-of [seals: table]: nothing -> table {
    $seals | group-by --to-table sid
    | each {|group|
        $group.items
        | sort-by ts
        | enumerate
        | each {|pair|
            let prev: list<int> = ($group.items | where ts < $pair.item.ts | get ts)
            {
                sid: $pair.item.sid
                t0: (if ($prev | length) > 0 { $prev | math max } else { 0 })
                t1: $pair.item.ts
                reason: $pair.item.reason
                steps: []
            }
        }
    }
    | flatten
}

# The slim tool steps of the given sessions, straight from the CLI database.
def steps-of [db: string, sids: list<string>]: nothing -> table {
    let inList: string = ('(' + ($sids | uniq | each {|sid| "'" + $sid + "'" } | str join ',') + ')')
    let sql: string = ("select session_id as sid, time_created as t,
        json_extract(data, '$.tool') as tool,
        json_extract(data, '$.state.status') as status,
        coalesce(json_extract(data, '$.state.input.file_path'), '') as path,
        substr(replace(coalesce(json_extract(data, '$.state.input.command'), json_extract(data, '$.state.input.description'), ''), char(10), ' '), 1, 110) as cmd
        from part
        where json_extract(data, '$.type') = 'tool' and
        session_id in " + $inList + "
        order by session_id, time_created")
    ^sqlite3 -readonly -json $db $sql | from json
}

# The real user messages (never the runtime's synthetic reminders) of the sessions.
def requests-of [db: string, sids: list<string>]: nothing -> table {
    let inList: string = ('(' + ($sids | uniq | each {|sid| "'" + $sid + "'" } | str join ',') + ')')
    let sql: string = ("select m.session_id as sid, m.time_created as t,
        substr(replace(json_extract(p.data, '$.text'), char(10), ' '), 1, 230) as txt
        from message m join part p on p.message_id = m.id
        where json_extract(m.data, '$.role') = 'user' and
        json_extract(p.data, '$.type') = 'text' and
        coalesce(json_extract(m.data, '$.synthetic'), 0) = 0 and
        m.session_id in " + $inList + "
        order by m.session_id, m.time_created")
    ^sqlite3 -readonly -json $db $sql | from json
}

# How many times each edited file was edited.
def edits-per-file [steps: list<Step>]: nothing -> list<int> {
    let edits: table = ($steps | where tool in $EDIT_TOOLS)
    if ($edits | length) == 0 {
        []
    } else {
        $edits | group-by --to-table path | update items {|group| $group.items | length } | get items
    }
}

# The largest value of a list, 0 when the list is empty.
def max-or-0 [values: list<int>]: nothing -> int {
    if ($values | length) == 0 { 0 } else { $values | math max }
}

# The drift flags of a step prefix. A prefix shorter than the horizon simply
# yields what exists. `late` = explored a lot without editing anything yet.
def flags-of [steps: list<Step>, horizon: string]: nothing -> record<reedit: bool, sprawl: bool, redloop: bool, errrate: bool, readheavy: bool, agent: bool, late: bool> {
    let n: int = ($steps | length)
    let perFile: list<int> = (edits-per-file $steps)
    let errs: int = ($steps | where status == error | length)
    let reads: int = ($steps | where tool in $READ_TOOLS | length)
    let firstEdit: list<int> = ($steps | enumerate | where item.tool in $EDIT_TOOLS | get index)
    let reeditAt: int = (if $horizon == 'all' { 3 } else { 2 })
    {
        reedit: ((max-or-0 $perFile) >= $reeditAt)
        sprawl: (($perFile | length) >= 4)
        redloop: ($errs >= 2)
        errrate: (($n >= 4) and (($errs / $n) >= 0.25))
        readheavy: (($n >= 6) and (($reads / $n) >= 0.5))
        agent: (($steps | where tool == Agent | length) >= 1)
        late: ((($firstEdit | length) == 0) and ($n >= 8))
    }
}

# True when any flag of the record is set.
def any-flag [flags: record]: nothing -> bool {
    $flags | columns | any {|name| $flags | get $name }
}

# Did the turn run any verification (test/build/lint) after its first edit?
def checked-after-edit [steps: list<Step>]: nothing -> bool {
    let firstEdit: list<int> = ($steps | enumerate | where item.tool in $EDIT_TOOLS | get index)
    if ($firstEdit | length) == 0 {
        true
    } else {
        let checks: int = ($steps | skip ($firstEdit | first)
            | where {|step| ($step.tool == 'Bash') and ($step.cmd =~ '(?i)test|gradlew|lint|check|spec|pytest|npm run') }
            | length)
        $checks > 0
    }
}

# One turn's features: the measured facts and the flags at 5, 10 and all steps.
def features-of [turn: Turn, requests: table]: nothing -> Features {
    let s: list<Step> = ($turn.steps | sort-by t)
    let n: int = ($s | length)
    let perFile: list<int> = (edits-per-file $s)
    let errs: int = ($s | where status == error | length)
    let edits: int = ($s | where tool in $EDIT_TOOLS | length)
    let asked: table = ($requests | where sid == $turn.sid and t >= ($turn.t0 - 60000) and t <= $turn.t1)
    let real: table = ($asked | where {|m| ($m.txt | str starts-with 'Contexto de memoria') == false })
    let f5: record = (flags-of ($s | first 5) '5')
    let f10: record = (flags-of ($s | first 10) '10')
    let fa: record = (flags-of $s 'all')
    {
        sid: $turn.sid
        reason: $turn.reason
        n: $n
        dur_min: ((($turn.t1 - $turn.t0) / 60000.0) | math round --precision 1)
        stalled_min: (((($turn.t1 - ($s | last | get t)) / 60000.0)) | math round --precision 1)
        files: ($perFile | length)
        max_per_file: (max-or-0 $perFile)
        errs: $errs
        edits: $edits
        request: (if ($real | length) > 0 { $real | last | get txt } else { '' })
        reedit_5: $f5.reedit, sprawl_5: $f5.sprawl, redloop_5: $f5.redloop, errrate_5: $f5.errrate, readheavy_5: $f5.readheavy, agent_5: $f5.agent, late_5: $f5.late, any_5: (any-flag $f5)
        reedit_10: $f10.reedit, sprawl_10: $f10.sprawl, redloop_10: $f10.redloop, errrate_10: $f10.errrate, readheavy_10: $f10.readheavy, agent_10: $f10.agent, late_10: $f10.late, any_10: (any-flag $f10)
        reedit_all: $fa.reedit, sprawl_all: $fa.sprawl, redloop_all: $fa.redloop, errrate_all: $fa.errrate, readheavy_all: $fa.readheavy, agent_all: $fa.agent, late_all: $fa.late, nocheck_all: ((checked-after-edit $s) == false), any_all: (any-flag $fa)
    }
}

# How well one signal at one horizon separates cancelled from the rest.
# precision = cancelled share among the flagged · lift = precision / base rate
# recall = cancelled turns the flag catches · coverage = turns it fires on.
def metric-of [rows: table, signal: string, horizon: string, base: float]: nothing -> Metric {
    let col: string = ($'($signal)_($horizon)')
    let hit: table = ($rows | where {|row| $row | get $col })
    let hitN: int = ($hit | length)
    let killed: int = ($hit | where reason == cancelled | length)
    let total: int = ($rows | length)
    let baseN: int = ($rows | where reason == cancelled | length)
    let precision: float = (if $hitN > 0 { $killed / $hitN } else { 0.0 })
    {
        signal: $signal
        at: $horizon
        flagged: $hitN
        cancelled_in_flagged: $killed
        precision_pct: (($precision * 100) | math round --precision 1)
        lift: ((if ($precision > 0.0) and ($base > 0.0) { $precision / $base } else { 0.0 }) | math round --precision 2)
        recall_pct: ((if $baseN > 0 { ($killed / $baseN) * 100 } else { 0.0 }) | math round --precision 1)
        coverage_pct: ((if $total > 0 { ($hitN / $total) * 100 } else { 0.0 }) | math round --precision 1)
    }
}

# The table of every signal at every horizon, most discriminating first.
def metric-table [rows: table, base: float]: nothing -> table {
    $SIGNALS | each {|signal|
        $HORIZONS
        | where {|horizon| ($signal != 'nocheck') or ($horizon == 'all') }
        | each {|horizon| metric-of $rows $signal $horizon $base }
    }
    | flatten
    | sort-by lift -r
}

# The facts of each verdict population, side by side.
def population-table [rows: table]: nothing -> table {
    $rows | group-by --to-table reason | update items {|group|
        {
            turns: ($group.items | length)
            avg_steps: ($group.items.n | math avg | math round --precision 1)
            avg_files: ($group.items.files | math avg | math round --precision 1)
            avg_max_reedit: ($group.items.max_per_file | math avg | math round --precision 2)
            avg_tool_errors: ($group.items.errs | math avg | math round --precision 2)
            avg_min: ($group.items.dur_min | math avg | math round --precision 1)
            with_3plus_reedit: ($group.items | where max_per_file >= 3 | length)
            no_check_after_edit: ($group.items | where nocheck_all | length)
        }
    } | get items
}

# One entry of the cancelled-turn sample: the facts, then the request.
def sample-line [pair: record<index: int, item: Features>]: nothing -> string {
    let row: Features = $pair.item
    let tag: int = ($pair.index / 4 | math floor)
    let head: string = $"[($tag)] n=($row.n) files=($row.files) maxreedit=($row.max_per_file) errs=($row.errs) min=($row.dur_min) · ($row.sid | str substring 0..13)"
    $"($head)\n      ($row.request | str substring 0..170)"
}

# The cancel causes, most specific first: the first row whose predicate
# holds names the turn. Mechanical on purpose — a wedge is not a drift.
def causes []: nothing -> list<record<name: string, when: closure>> {
    [
        {name: 'a. wedge: stalled over 10 min before the cancel', when: {|row: Features| $row.stalled_min > 10.0 }}
        {name: 'b. quick stop: 5 steps or less', when: {|row: Features| $row.n <= 5 }}
        {name: 'c. long run: more than 50 steps', when: {|row: Features| $row.n > 50 }}
        {name: 'd. middle: 6 to 50 steps', when: {|row: Features| true }}
    ]
}

# The cause of one cancelled turn.
def cause-of [row: Features]: nothing -> string {
    let rows: list<record<name: string, when: closure>> = (causes)
    $rows | where {|cause| do $cause.when $row } | first | get name
}

# The cancelled turns grouped by cause, with the steps each cause wasted.
def cause-table [rows: table]: nothing -> table {
    let killedRows: table = ($rows | where reason == cancelled)
    let wasted: int = ($killedRows.n | math sum)
    $killedRows
    | upsert cause {|row| cause-of $row }
    | group-by --to-table cause
    | update items {|group|
        {
            turns: ($group.items | length)
            avg_steps: ($group.items.n | math avg | math round --precision 1)
            steps_wasted: ($group.items.n | math sum)
            share_of_wasted_steps: (((($group.items.n | math sum) / $wasted) * 100) | math round --precision 1)
            with_2plus_errors: ($group.items | where errs >= 2 | length)
        }
    }
    | rename cause items
    | update items {|group| $group.items | insert cause $group.cause }
    | get items
    | flatten
}

def main []: nothing -> nothing {
    let home: string = $env.HOME
    let log: string = ($home | path join '.zcode/bot-kotlin/logs/launchd.out.log')
    let db: string = ($home | path join '.zcode/cli/db/db.sqlite')

    let seals: table = (seals-of $log)
    let sids: list<string> = ($seals | get sid | uniq)
    let steps: table = (steps-of $db $sids)
    let requests: table = (requests-of $db $sids)
    print $"sealed turns in the log: ($seals | length) · sessions: ($sids | length) · tool steps loaded: ($steps | length) · user messages: ($requests | length)"

    let rows: table = (turns-of $seals)
        | each {|turn|
            $turn
            | update steps {|t| $steps | where sid == $t.sid and t > $t.t0 and t <= $t.t1 }
        }
        | where {|turn| ($turn.steps | length) > 0 }
        | each {|turn| features-of $turn $requests }

    let matched: int = ($rows | length)
    let killedN: int = ($rows | where reason == cancelled | length)
    let okN: int = ($rows | where reason == success | length)
    let base: float = ($killedN / $matched)
    let basePct: float = (($base * 100) | math round --precision 1)
    print $"turns matched to real steps: ($matched) · cancelled ($killedN) = ($basePct) in 100 · success ($okN)"

    print "\n=== A. Where the cancel lands (step count of the cancelled turns) ==="
    $rows | where reason == cancelled
    | upsert bucket {|row| bucket-of $row.n }
    | group-by --to-table bucket | update items {|group| $group.items | length } | rename bucket cancelled
    | upsert share_pct {|row| ((($row.cancelled / $killedN) * 100) | math round --precision 1) }
    | sort-by bucket | table -e | print

    print "\n=== B. Cancelled vs success — the measured facts ==="
    population-table $rows | table -e -w 260 | print

    print $"\n=== C. Discrimination — base rate of a cancelled turn = ($basePct) in 100 · lift 1.0 means no signal ==="
    metric-table $rows $base | select signal at flagged cancelled_in_flagged precision_pct lift recall_pct coverage_pct | table -e -w 260 | print

    print "\n=== D. Sample of cancelled turns — for a human read of the cause (every 4th) ==="
    $rows | where reason == cancelled
    | sort-by sid
    | enumerate
    | where index mod 4 == 0
    | each {|pair| sample-line $pair }
    | str join "\n"
    | print

    print "\n=== E. What the cancel actually was — mechanical causes ==="
    cause-table $rows | table -e -w 260 | print

    # The features, for ad-hoc questions without re-reading the sources.
    $rows | to json | save --force ($home | path join '.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/replay-rows.json')
}
