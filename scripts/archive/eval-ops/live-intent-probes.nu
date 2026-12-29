#!/usr/bin/env nu

const URL: string = "http://127.0.0.1:8765/rag/answer"
const RESULT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/live-intent-probes.json"

type Probe = record<id: string, group: string, question: string, expect: list<string>>
type ProbeResult = record<id: string, group: string, question: string, outcome: string, answer: string, citations: list<string>, mentions: bool>

const PROBES: list<Probe> = [
    {id: "kotlin-sealed-states", group: "kotlin", question: "In Kotlin, how should I model loading, success, and failure states so invalid combinations are impossible?", expect: ["sealed interface", "sealed class"]}
    {id: "kotlin-exhaustive-when", group: "kotlin", question: "In Kotlin, why should a when over a sealed interface omit a catch-all else during pattern matching?", expect: ["exhaustive", "compiler"]}
    {id: "kotlin-parse-boundary", group: "kotlin", question: "In Kotlin, where should untrusted JSON be parsed into an ADT, and what should downstream code do instead of null checks?", expect: ["boundary", "parse"]}
    {id: "kotlin-data-object", group: "kotlin", question: "In Kotlin, when is data object useful in a sealed hierarchy?", expect: ["data object", "singleton"]}
    {id: "kotlin-validated", group: "kotlin", question: "In Kotlin or kap, how do I validate several fields and collect every error instead of stopping at the first?", expect: ["Validated", "applicative"]}
    {id: "kotlin-dependent-errors", group: "kotlin", question: "In Kotlin or kap, how do I chain fallible steps when each step needs the previous result?", expect: ["Either", "andThen", "Monad"]}

    {id: "nu-absence", group: "nushell", question: "In Nushell, how do I represent an absent value without using an empty string sentinel?", expect: ["null", "Opt", "Option"]}
    {id: "nu-result", group: "nushell", question: "In Nushell, how can a function return success or failure as a value instead of throwing?", expect: ["Result", "Res", "tagged record", "err"]}
    {id: "nu-fold", group: "nushell", question: "In Nushell, how do I fold a list into one value without a mutable accumulator?", expect: ["reduce", "fold"]}
    {id: "nu-parallel", group: "nushell", question: "In Nushell, how do I run three independent jobs and combine their results?", expect: ["par-each", "traverse-jobs", "job spawn", "applicative"]}
    {id: "nu-event-wait", group: "nushell", question: "In Nushell, how do I wait for a job without polling or an arbitrary sleep?", expect: ["job recv", "timeout"]}
    {id: "nu-dispatch", group: "nushell", question: "In Nushell, how can I replace a long if/else command dispatch with a table of predicates and closures?", expect: ["table", "predicate", "closure"]}

    {id: "fp-maybe", group: "fp", question: "I have a value that is usually present but sometimes absent. Which FP abstraction fits, and when is it not enough?", expect: ["Maybe", "Option"]}
    {id: "fp-applicative-stream", group: "fp", question: "Three independent processes produce results. When is this Applicative and when is it streaming with backpressure?", expect: ["Applicative", "backpressure"]}
    {id: "fp-reader", group: "fp", question: "I am passing configuration through every function call. Which FP pattern removes that plumbing without a global variable?", expect: ["Reader", "dependency"]}
    {id: "fp-io-edge", group: "fp", question: "How do I keep business logic pure when it needs a database, a clock, and HTTP calls?", expect: ["edge", "pure core", "IO"]}
    {id: "fp-applicative-monad", group: "fp", question: "What is the practical difference between Applicative and Monad for effectful computations?", expect: ["independent", "dependent", "previous"]}
    {id: "fp-laws", group: "fp", question: "How do property tests prove that a functional abstraction still obeys its laws after refactoring?", expect: ["property", "invariant", "law"]}

    {id: "brain-provider-model", group: "system", question: "Which embedding provider and model does this brain use in production?", expect: ["opencode", "qwen3-embedding-8b"]}
    {id: "brain-embedding-dimensions", group: "system", question: "How many dimensions does this brain's Qwen3 embedding model produce?", expect: ["4096"]}
    {id: "brain-migrator-lock", group: "system", question: "Which advisory lock id does this brain's migration runner take?", expect: ["727001"]}
    {id: "brain-memory-half-life", group: "system", question: "How long is this brain's memory half-life by default?", expect: ["30"]}
    {id: "brain-bus-metrics", group: "system", question: "Where does this brain expose bus lag and duplicate counters?", expect: ["/metrics", "Prometheus", "observability"]}
    {id: "brain-breaker-threshold", group: "system", question: "After how many consecutive failures does this brain's embedding circuit breaker open?", expect: ["five", "5"]}
]

def invoke [probe: Probe]: nothing -> ProbeResult {
    let attempt: record = (try {
        {response: (http post -t application/json $URL {query: $probe.question, k: 5})}
    } catch {|err|
        {error: $err.msg}
    })
    if "error" in ($attempt | columns) {
        return {
            id: $probe.id
            group: $probe.group
            question: $probe.question
            outcome: "error"
            answer: $attempt.error
            citations: []
            mentions: false
        }
    }
    let response: record = $attempt.response
    let outcome: record = $response.outcome
    let answer: string = $outcome.answer
    let normalized: string = ($answer | str downcase)
    let citations: list<string> = ($outcome.citations? | default [] | each {|citation| $citation.uri })
    let mentions: bool = ($probe.expect | any {|needle| $normalized | str contains ($needle | str downcase) })
    {
        id: $probe.id
        group: $probe.group
        question: $probe.question
        outcome: $outcome.type
        answer: $answer
        citations: $citations
        mentions: $mentions
    }
}

def main []: nothing -> nothing {
    mut results: list<ProbeResult> = []
    for probe in $PROBES {
        print $"==> ($probe.id)"
        let result: ProbeResult = (invoke $probe)
        $results = ($results | append $result)
        {updatedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), results: $results}
            | to json | save --force $RESULT
        print $"($result.outcome) · expectation mentioned: ($result.mentions) · citations: ($result.citations | length)"
    }
    print ($results | select id group outcome mentions | table)
    print $"RECEIPT ($RESULT)"
}
