# probe-battery.nu — the joint RAG verification battery: every probe class
# against the deployed serve, graded against ground truth we both know.
# Read-only: queries only, nothing written.

type Probe = record<query: string, gt: string>

# gt = the expected verdict: relevant (corpus answers it) · noise (corpus
# has nothing) · boundary (0.55-0.57 band, either verdict acceptable — the
# interesting class) · law:<name> (a synonym leg should surface this law).
const PROBES: list<Probe> = [
    {query: "functional programming", gt: "relevant"},
    {query: "kap functor applicative monad laws", gt: "relevant"},
    {query: "lipstick", gt: "noise"},
    {query: "world cup predictions", gt: "noise"},
    {query: "rust borrow checker", gt: "boundary"},
    {query: "react hooks useEffect", gt: "boundary"},
    {query: "inflation macro economics", gt: "noise"},
    {query: "por qué kap existe", gt: "relevant"},
    {query: "ley de tipado estático nushell", gt: "relevant"},
    {query: "how to branch on data without else-if chains", gt: "law:anti-patterns"},
    {query: "how to collect all the errors", gt: "law:anti-patterns"},
    {query: "dealing with nullable values safely", gt: "law:anti-patterns"},
    {query: "emit-to", gt: "relevant"},
    {query: "traverse-validated", gt: "relevant"},
    {query: "kap", gt: "relevant"},
    {query: "nushell job spawn watch reactive", gt: "relevant"},
]

# One probe → one verdict row. A failed serve call is an honest ERROR row,
# never the whole battery's death (parse-don't-validate at the boundary:
# the serve's JSON parses once, a bad payload becomes a tagged row).
def probe [p: Probe]: nothing -> record<query: string, gt: string, relevant: bool, topSim: float, top1: string> {
    let body: string = ({query: $p.query, k: 3} | to json)
    let out: record = (do { curl -s -X POST -H 'Content-Type: application/json' -d $body http://127.0.0.1:8765/rag/query } | complete)
    let parsed: record = (try { $out.stdout | from json } catch { {} })
    if ($parsed | is-empty) {
        let why: string = (if $out.exit_code != 0 { "curl failed" } else { "unparsable response" })
        {query: ($p.query | str substring 0..39), gt: $p.gt, relevant: false, topSim: 0.0, top1: $"ERROR — ($why)"}
    } else {
        let top1: string = ($parsed.citations | get -o 0 | default {title: "-"} | get title | str substring 0..39)
        {
            query: ($p.query | str substring 0..39)
            gt: $p.gt
            relevant: ($parsed.relevant? | default true)
            topSim: ($parsed.topSimilarity? | default 0.0 | math round --precision 3)
            top1: $top1
        }
    }
}

def main []: nothing -> nothing {
    let total: int = ($PROBES | length)
    print $"battery: ($total) probes · each one is a serve round-trip — a slow line is normal, not a hang"
    let rows: list<record<query: string, gt: string, relevant: bool, topSim: float, top1: string>> = ($PROBES | enumerate | each {|e|
        let r: record<query: string, gt: string, relevant: bool, topSim: float, top1: string> = (probe $e.item)
        print $"[($e.index + 1) of ($total)] ($r.query) → relevant=($r.relevant) sim=($r.topSim) · top: ($r.top1)"
        $r
    })
    print "== summary =="
    print ($rows | table -w 100)
}
