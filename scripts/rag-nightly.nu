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
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/nushell-fp/mods/proc.nu fold-stderr

export type BinPath = string
export type DockerPath = string
export type KeyPath = path
export type ApiKey = string
export type Text = string
export type Stamp = string
export type Count = int
export type Gate = float
export type OkFlag = bool
export type Misses = list<string>
export type MissesText = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type EvalScore = record<passed: Count, total: Count, gate: Gate, ok: OkFlag, misses: Misses>

# boundary: the eval report is untrusted CLI JSON; only its documented fields are read, with defaults.
export type ScoreAnswer = any

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
# launchd's PATH (the plist) carries no /opt/homebrew/bin; the store export
# runs docker by absolute path so the English gate works under launchd too.
const DOCKER: DockerPath = "/opt/homebrew/bin/docker"

# launchd does not inherit the login shell: every CLI leg needs the embedding
# key from the same durable file used by serve-brain.nu and health-check.nu.
const KEY_FILE: KeyPath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

# The eval report's score as a tagged value: {passed, total, gate, ok, misses}
def read-score [stdout: Text]: nothing -> EvalScore {
    let parsed: ScoreAnswer = ($stdout | from json)
    let passed: Count = ($parsed.passed? | default 0)
    let total: Count = ($parsed.cases? | default [] | length)
    let gate: Gate = ($parsed.gate? | default 1.0)
    let misses: Misses = ($parsed.cases? | default []
        | where {|c| not ($c.ok? | default false) }
        | each {|c| ($c.id? | default '') }
        | where {|m| $m | is-not-empty })
    let ok: OkFlag = ($total > 0) and (($passed / $total) >= $gate)
    {passed: $passed, total: $total, gate: $gate, ok: $ok, misses: $misses}
}

# pure: the two measured axes as one honest Telegram line
export def score-line [embed: EvalScore, rerank: EvalScore]: nothing -> Text {
    $"embed ($embed.passed)/($embed.total) · rerank ($rerank.passed)/($rerank.total)"
}

# pure: the night is green only when both axes pass their gate
export def night-ok [embed: EvalScore, rerank: EvalScore]: nothing -> OkFlag {
    ($embed.ok and $rerank.ok)
}

export def read-embedding-key [key_file: KeyPath]: nothing -> ApiKey {
    if not ($key_file | path exists) { return "" }
    open --raw $key_file | str trim
}

# The English gate (ADR-009): export the store and fail the night when
# Spanish prose reaches the index. Red does not abort the rest — the alarm is
# the record. Its own helper keeps main free of a nested branch.
def english-gate []: nothing -> nothing {
    let docExport: ShellRun = (
        "SELECT row_to_json(t) FROM (SELECT id, source, uri, length(content) AS bytes, left(content, 40000) AS sample FROM documents ORDER BY id) t"
        | ^$DOCKER exec -i agent-brain-pg psql -U brain -d agent_brain -At -f - | complete
    )
    if $docExport.exit_code != 0 {
        print "the docs export failed — the English gate cannot run tonight"
        print (fold-stderr $docExport | str substring 0..300)
        return
    }
    $docExport.stdout | save --force /tmp/rag-nightly-docs.jsonl
    let english: ShellRun = (^$nu.current-exe /Users/lattenero/Scripts/scripts/rag-english-check.nu /tmp/rag-nightly-docs.jsonl --check --out /tmp/rag-nightly-non-english.tsv | complete)
    print $"english check: exit ($english.exit_code)"
    if $english.exit_code != 0 {
        announce-loud $"🌙 <b>RAG English gate FAILED</b> — Spanish prose reached the index; the failing rows are in /tmp/rag-nightly-non-english.tsv"
    }
}

def main []: nothing -> nothing {
    let embedding_key: ApiKey = (read-embedding-key $KEY_FILE)
    if ($embedding_key | is-not-empty) {
        load-env {OPENCODE_API_KEY: $embedding_key, GLM_API_KEY: $embedding_key}
    }

    let stamp: Stamp = (date now | format date '%Y-%m-%d %H:%M')
    print $"== rag-nightly ($stamp) =="

    # The CURATED layer first (corpus.txt: the KB notes, the Scripts hub, the
    # deploy scripts) — this is the line the header always claimed and the
    # body never ran: only index-repos was refreshed, so a note committed to
    # nushell-kb/notes stayed invisible until someone ran `index` by hand
    # (measured 24/11: the day's traps note was missing after a commit + a
    # nightly). Both legs are incremental; each reports its own exit.
    let curated: ShellRun = (do { ^$BIN index } | complete)
    print $"index corpus.txt: exit ($curated.exit_code)"
    if $curated.exit_code != 0 {
        print "index (corpus.txt) failed — the repo walker and the eval still run"
        print (fold-stderr $curated | str substring 0..400)
    }

    let index: ShellRun = (do { ^$BIN index-repos } | complete)
    print $"index-repos: exit ($index.exit_code)"
    if $index.exit_code != 0 {
        print "index-repos failed — the eval leg still runs on the previous index"
        print (fold-stderr $index | str substring 0..400)
    }

    english-gate

    let eval: ShellRun = (do { ^$BIN eval --suite real-questions } | complete)
    print $"eval real-questions: exit ($eval.exit_code)"
    if $eval.exit_code != 0 {
        print (fold-stderr $eval | str substring 0..400)
        announce-loud $"🌙 <b>RAG nightly FAILED</b> — the eval did not run: (fold-stderr $eval | str substring 0..200)"
        return
    }

    let score: EvalScore = (read-score $eval.stdout)
    print $"score (embed axis): ($score.passed)/($score.total) gate ($score.gate) ok=($score.ok)"

    # The PRODUCTION axis: the server runs the listwise chat rerank, so the bare
    # embed score measures a pipeline production does not serve. Both numbers
    # ride the same Telegram line; either gate miss speaks loud.
    let rerank: ShellRun = (do { ^$BIN eval --suite real-questions --rerank } | complete)
    print $"eval real-questions --rerank: exit ($rerank.exit_code)"
    if $rerank.exit_code != 0 {
        print (fold-stderr $rerank | str substring 0..300)
    }
    let rerankScore: EvalScore = if $rerank.exit_code == 0 {
        (read-score $rerank.stdout)
    } else {
        ($score | update passed 0 | update total 0 | update ok false)
    }
    print $"score (rerank axis): ($rerankScore.passed)/($rerankScore.total) gate ($rerankScore.gate) ok=($rerankScore.ok)"

    let line: Text = (score-line $score $rerankScore)
    if (night-ok $score $rerankScore) {
        announce $"🌙 RAG nightly: ($line) ✅ gate ($score.gate)"
    } else {
        let misses: MissesText = (($score.misses ++ $rerankScore.misses) | str join ", ")
        announce-loud $"🌙 <b>RAG nightly FELL BELOW the gate</b> — ($line), gate ($score.gate), rerank exit ($rerank.exit_code). Misses: ($misses)"
    }

    # production-recall is SHIPPED but NOT nightly yet (the brain-instrument
    # unit's find, measured live 30/11): its 41 expected uris are the FIXTURE
    # basenames, and the production corpus holds none of them — the knowledge
    # is real (the 727001 fact lives in Config.kt and ADR 0007) but under other
    # document names, so the first live run scored 0/41 with plausible top
    # hits. The ground truth needs a remap to the real docs before this leg
    # earns a nightly alarm; for now `agent-brain eval --suite
    # production-recall` stays a manual probe.

    # The application-specific leg: grade the production rag_query log with the
    # judge. Nothing to grade exits 0 quietly; a gate miss speaks LOUD — same
    # law as the suite above.
    let usage: ShellRun = (do { ^$BIN usage-eval } | complete)
    print $"usage-eval: exit ($usage.exit_code)"
    if $usage.exit_code != 0 {
        print (fold-stderr $usage | str substring 0..300)
        announce-loud $"🌙 <b>Usage eval FELL BELOW the gate</b> — (fold-stderr $usage | str substring 0..200)"
    }

    # The shadow leg (plan v2 T1): judge the newest completed bot turns on the
    # rubric — the daily quality number for the REPLIES. Nothing new exits 0
    # quietly; a gate miss speaks LOUD with the average.
    let shadow: ShellRun = (do { ^$BIN shadow-eval } | complete)
    print $"shadow-eval: exit ($shadow.exit_code)"
    if $shadow.exit_code != 0 {
        print ($shadow.stderr | str substring 0..300)
        let parsed: ScoreAnswer = ($shadow.stdout | from json)
        let passed: Count = ($parsed.passed? | default 0)
        let total: Count = ($parsed.total? | default 0)
        announce-loud $"🌙 <b>Shadow eval FELL BELOW the gate</b> — ($passed)/($total) turns at rubric 4+."
    }

    # U22: the fleet's numbers (first-pass, rumbo) measured and recorded daily
    # — the ledger keeps the rows, /learn shows them. A failure does not fail
    # the night; the alarm speaks.
    let numbers: ShellRun = (do { ^$nu.current-exe /Users/lattenero/Scripts/scripts/eval-numbers.nu } | complete)
    print $"eval-numbers: exit ($numbers.exit_code)"
    if $numbers.exit_code != 0 {
        print (fold-stderr $numbers | str substring 0..300)
        announce-loud "🌙 <b>eval-numbers FAILED</b> — the fleet numbers did not land in the ledger"
    }
}
