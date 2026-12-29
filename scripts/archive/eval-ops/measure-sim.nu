# measure-sim.nu — the confidence-floor measurement: top-1 cosine similarity
# of known-RELEVANT queries (ground truth in the corpus) vs NOISE queries,
# against the live agent_brain chunks. The number where the two batteries
# separate is the floor candidate — measured, never assumed.

type Probe = record<query: string, class: string>

# Ground truth: each relevant query's answer document exists in the corpus.
const PROBES: list<Probe> = [
    {query: "denotational ladder design method", class: "relevant"},
    {query: "how should validation errors accumulate across a list", class: "relevant"},
    {query: "union type alias nushell type keyword", class: "relevant"},
    {query: "protect-set fixpoint descendant expansion", class: "relevant"},
    {query: "launchd one-shot plist nushell script", class: "relevant"},
    {query: "cómo funciona el RAG híbrido", class: "relevant"},
    {query: "RRF reciprocal rank fusion constant", class: "relevant"},
    {query: "anti-patterns else-if mode table law", class: "relevant"},
    {query: "how to bake sourdough bread at home", class: "noise"},
    {query: "best pizza in Buenos Aires", class: "noise"},
    {query: "quantum entanglement explained simply", class: "noise"},
    {query: "garden plants that grow in shade", class: "noise"},
    {query: "formula one tire strategy", class: "noise"},
    {query: "how to train for a marathon", class: "noise"},
]

# Top-1 cosine similarity of one query against the live chunks.
def top-sim [query: string]: nothing -> float {
    let emb: record = (http post -t application/json "http://localhost:11434/api/embed"
        {model: "nomic-embed-text", input: $query})
    let vec: string = ($emb.embeddings | get 0 | to json -r)
    let sqlHead: string = "SELECT 1 - (embedding <=> '"
    let sqlTail: string = "'::vector) AS sim FROM chunks WHERE embed_model = 'nomic-embed-text' ORDER BY embedding <=> '"
    let sql: string = ($sqlHead + $vec + $sqlTail + $vec + "'::vector LIMIT 1")
    let out: record = (do { docker exec agent-brain-pg psql -U brain -d agent_brain -t -A -c $sql } | complete)
    ($out.stdout | str trim | into float)
}

def main []: nothing -> nothing {
    let rows: list<record<query: string, class: string, topSim: float>> = ($PROBES | each {|p|
        {query: $p.query, class: $p.class, topSim: (top-sim $p.query)}
    })
    let sorted: list<record<query: string, class: string, topSim: float>> = ($rows | sort-by topSim)
    print ($sorted | each {|r| {class: $r.class, topSim: $r.topSim, query: ($r.query | str substring 0..44)}} | table)
    let rel: list<float> = ($rows | where class == relevant | get topSim)
    let noi: list<float> = ($rows | where class == noise | get topSim)
    print $"relevant: min=($rel | math min | math round --precision 4) · max=($rel | math max | math round --precision 4)"
    print $"noise:    min=($noi | math min | math round --precision 4) · max=($noi | math max | math round --precision 4)"
}
