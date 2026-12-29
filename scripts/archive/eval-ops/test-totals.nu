#!/opt/homebrew/bin/nu
# test-totals.nu — sums Gradle's JUnit XML results under a repo's modules:
# suites, tests, skipped, failures, errors; then lists the LLM/plan suites.

# aliases: strict

export type RepoRoot = string
export type SuiteName = string
export type SuiteRow = record<name: SuiteName, tests: int, skipped: int, failures: int, errors: int>
export type SuiteRows = list<SuiteRow>
export type Totals = record<suites: int, tests: int, skipped: int, failures: int, errors: int>
export type Pattern = string

const LLMSuites: Pattern = 'Llm|Plan|Translator|WithSecondary|Poller|SlowPhase|TgApi'

# one row per JUnit XML suite file
# effect: filesystem
def suite-rows [root: RepoRoot]: nothing -> SuiteRows {
    glob $"($root)/modules/*/build/test-results/test/*.xml"
    | each {|file|
        open --raw $file
        | parse -r '<testsuite name="(?<name>[^"]+)" tests="(?<tests>\d+)" skipped="(?<skipped>\d+)" failures="(?<failures>\d+)" errors="(?<errors>\d+)"'
        | into int tests skipped failures errors
        | get 0
    }
    | flatten
}

# pure
def total [rows: SuiteRows]: nothing -> Totals {
    $rows
    | reduce --fold {suites: 0, tests: 0, skipped: 0, failures: 0, errors: 0} {|row, acc|
        {
            suites: ($acc.suites + 1),
            tests: ($acc.tests + $row.tests),
            skipped: ($acc.skipped + $row.skipped),
            failures: ($acc.failures + $row.failures),
            errors: ($acc.errors + $row.errors),
        }
    }
}

# effect: filesystem, stdout
def main [root: RepoRoot]: nothing -> nothing {
    let rows: SuiteRows = (suite-rows $root)
    print (total $rows)
    print ($rows | where name =~ $LLMSuites)
}
