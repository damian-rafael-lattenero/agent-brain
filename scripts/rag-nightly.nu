#!/opt/homebrew/bin/nu
# rag-nightly.nu — the 04:00 RAG health loop: refresh the index from the
# corpus globs, then MEASURE the retrieval with the real-questions suite and
# leave the score in the ledger (and the log). A night that indexes without
# measuring cannot say whether the RAG got better or worse.
#
# The index agent (com.zcode.agent-brain-index) runs this. The score ALWAYS
# rides Telegram (one honest line — the daily quality heartbeat); a score
# below the suite's gate speaks LOUD with the misses. A failure in the eval
# leg does not fail the night — the ledger row is the record, the message is
# the alarm.

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/nushell-fp/mods/proc.nu fold-stderr

const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
# launchd's PATH (the plist) carries no /opt/homebrew/bin; the store export
# runs docker by absolute path so the English gate works under launchd too.
const DOCKER: string = "/opt/homebrew/bin/docker"

# The type aliases (the owner's 22/11 law): the shapes read once, the
# signatures spell the name.
type EvalScore = record<passed: int, total: int, gate: float, ok: bool, misses: list<string>>

# The eval report's score as a tagged value: {passed, total, gate, ok, misses}
def read-score [stdout: string]: nothing -> EvalScore {
    let parsed: record = ($stdout | from json)
    let passed: int = ($parsed.passed? | default 0)
    let total: int = ($parsed.cases? | default [] | length)
    let gate: float = ($parsed.gate? | default 1.0)
    let misses: list<string> = ($parsed.cases? | default [] | where {|c| not ($c.ok? | default false) } | get id? | default [])
    let ok: bool = ($total > 0) and (($passed / $total) >= $gate)
    {passed: $passed, total: $total, gate: $gate, ok: $ok, misses: $misses}
}

def main []: nothing -> nothing {
    let stamp: string = (date now | format date '%Y-%m-%d %H:%M')
    print $"== rag-nightly ($stamp) =="

    # The CURATED layer first (corpus.txt: the KB notes, the Scripts hub, the
    # deploy scripts) — this is the line the header always claimed and the
    # body never ran: only index-repos was refreshed, so a note committed to
    # nushell-kb/notes stayed invisible until someone ran `index` by hand
    # (measured 24/11: the day's traps note was missing after a commit + a
    # nightly). Both legs are incremental; each reports its own exit.
    let curated: record = (do { ^$BIN index } | complete)
    print $"index corpus.txt: exit ($curated.exit_code)"
    if $curated.exit_code != 0 {
        print "index (corpus.txt) failed — the repo walker and the eval still run"
        print (fold-stderr $curated | str substring 0..400)
    }

    let index: record = (do { ^$BIN index-repos } | complete)
    print $"index-repos: exit ($index.exit_code)"
    if $index.exit_code != 0 {
        print "index-repos failed — the eval leg still runs on the previous index"
        print (fold-stderr $index | str substring 0..400)
    }

    # The English gate (ADR-009): export the store and fail the night when
    # Spanish prose reaches the index. Red does not abort the rest — the
    # alarm is the record. The checker lives in the fleet hub.
    let docExport: record = (
        "SELECT row_to_json(t) FROM (SELECT id, source, uri, length(content) AS bytes, left(content, 40000) AS sample FROM documents ORDER BY id) t"
        | ^$DOCKER exec -i agent-brain-pg psql -U brain -d agent_brain -At -f - | complete
    )
    if $docExport.exit_code != 0 {
        print "the docs export failed — the English gate cannot run tonight"
        print (fold-stderr $docExport | str substring 0..300)
    } else {
        $docExport.stdout | save --force /tmp/rag-nightly-docs.jsonl
        let english: record = (^$nu.current-exe /Users/lattenero/Scripts/scripts/rag-english-check.nu /tmp/rag-nightly-docs.jsonl --check --out /tmp/rag-nightly-non-english.tsv | complete)
        print $"english check: exit ($english.exit_code)"
        if $english.exit_code != 0 {
            announce-loud $"🌙 <b>RAG English gate FAILED</b> — Spanish prose reached the index; the failing rows are in /tmp/rag-nightly-non-english.tsv"
        }
    }

    let eval: record = (do { ^$BIN eval --suite real-questions } | complete)
    print $"eval real-questions: exit ($eval.exit_code)"
    if $eval.exit_code != 0 {
        print (fold-stderr $eval | str substring 0..400)
        announce-loud $"🌙 <b>RAG nightly FAILED</b> — the eval did not run: (fold-stderr $eval | str substring 0..200)"
        return
    }

    let score: EvalScore = (read-score $eval.stdout)
    print $"score: ($score.passed)/($score.total) gate ($score.gate) ok=($score.ok)"
    if $score.ok {
        announce $"🌙 RAG nightly: ($score.passed)/($score.total) ✅ gate ($score.gate)"
    } else {
        let misses: string = ($score.misses | str join ", ")
        announce-loud $"🌙 <b>RAG nightly FELL BELOW the gate</b> — ($score.passed)/($score.total) con gate ($score.gate). Misses: ($misses)"
    }

    # The production layer (the brain-instrument unit): the 41 known-answer
    # questions against the LIVE store — the number the fixture suite cannot
    # give (fixture blindness: 33/33 in the lab, ~0.66 recall@5 in production,
    # probe-rerank 18/11). A miss here is a corpus finding for the gap ledger
    # and the corpus doctor; it never fails the night.
    let prod: record = (do { ^$BIN eval --suite production-recall } | complete)
    print $"eval production-recall: exit ($prod.exit_code)"
    if ($prod.stdout | is-empty) {
        print (fold-stderr $prod | str substring 0..400)
        announce-loud '🌙 <b>Production recall did not run</b> — the live suite failed before a score'
    } else {
        let ps: EvalScore = (read-score $prod.stdout)
        print $"production score: ($ps.passed)/($ps.total) gate ($ps.gate) ok=($ps.ok)"
        if $ps.ok {
            announce $"🌙 RAG production-recall: ($ps.passed)/($ps.total) ✅ gate ($ps.gate)"
        } else {
            let pmisses: string = ($ps.misses | str join ", ")
            announce-loud $"🌙 <b>Production recall FELL BELOW the gate</b> — ($ps.passed)/($ps.total) gate ($ps.gate). Misses: ($pmisses)"
        }
    }

    # The application-specific leg: grade the production rag_query log with the
    # judge. Nothing to grade exits 0 quietly; a gate miss speaks LOUD — same
    # law as the suite above.
    let usage: record = (do { ^$BIN usage-eval } | complete)
    print $"usage-eval: exit ($usage.exit_code)"
    if $usage.exit_code != 0 {
        print (fold-stderr $usage | str substring 0..300)
        announce-loud $"🌙 <b>Usage eval FELL BELOW the gate</b> — (fold-stderr $usage | str substring 0..200)"
    }

    # The shadow leg (plan v2 T1): judge the newest completed bot turns on the
    # rubric — the daily quality number for the REPLIES. Nothing new exits 0
    # quietly; a gate miss speaks LOUD with the average.
    let shadow: record = (do { ^$BIN shadow-eval } | complete)
    print $"shadow-eval: exit ($shadow.exit_code)"
    if $shadow.exit_code != 0 {
        print ($shadow.stderr | str substring 0..300)
        let parsed: record = ($shadow.stdout | from json)
        let passed: int = ($parsed.passed? | default 0)
        let total: int = ($parsed.total? | default 0)
        announce-loud $"🌙 <b>Shadow eval FELL BELOW the gate</b> — ($passed)/($total) turns at rubric 4+."
    }

    # U22: the fleet's numbers (first-pass, rumbo) measured and recorded daily
    # — the ledger keeps the rows, /learn shows them. A failure does not fail
    # the night; the alarm speaks.
    let numbers: record = (do { ^$nu.current-exe /Users/lattenero/Scripts/scripts/eval-numbers.nu } | complete)
    print $"eval-numbers: exit ($numbers.exit_code)"
    if $numbers.exit_code != 0 {
        print (fold-stderr $numbers | str substring 0..300)
        announce-loud "🌙 <b>eval-numbers FAILED</b> — the fleet numbers did not land in the ledger"
    }
}
