#!/usr/bin/env nu
# Run a kernel eval with a bounded provider-retry wrapper. It retries only when
# the report has zero cases AND the stderr says the provider is overloaded;
# any completed eval (even a failing gate) is returned unchanged.
# aliases: strict

type LabelText = string
type Seconds = int
type Count = int
type Flag = bool
type Text = string
type FilePath = path
type Deadline = datetime

const RUNNER: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-kernel.nu"
const BUDGET_SECONDS: Seconds = 1800
const FIRST_DELAY_SECONDS: Seconds = 15
const MAX_DELAY_SECONDS: Seconds = 60

def report-total [path: FilePath]: nothing -> Count {
    try { (open $path | get total) } catch { 0 }
}

def provider-error [path: FilePath]: nothing -> Flag {
    let text: Text = (try { open --raw $path } catch { "" })
    (($text | str contains "429") or ($text | str contains "overloaded"))
}

def attempt [
    suite: FilePath
    label: LabelText
    outdir: FilePath
    deadline: Deadline
    delay: Seconds
]: nothing -> Flag {
    print $"attempt ($label) — retry delay ($delay)s"
    ^nu $RUNNER --suite $suite --label $label --outdir $outdir
    let report: FilePath = ($outdir | path join $"($label)-report.json")
    let stderr: FilePath = ($outdir | path join $"($label)-stderr.log")
    let total: Count = (report-total $report)
    if $total > 0 {
        print $"completed ($label): ($total) cases"
        return true
    }
    if not (provider-error $stderr) {
        print $"stopped ($label): zero cases without a provider-overload signal"
        return false
    }
    if (date now) >= $deadline {
        print $"stopped ($label): provider budget exhausted"
        return false
    }
    sleep ($delay * 1sec)
    attempt $suite $label $outdir $deadline ([($delay * 2) $MAX_DELAY_SECONDS] | math min)
}

def main [--suite: FilePath, --label: LabelText, --outdir: FilePath]: nothing -> nothing {
    let deadline: Deadline = ((date now) + ($BUDGET_SECONDS * 1sec))
    let ok: Flag = (attempt $suite $label $outdir $deadline $FIRST_DELAY_SECONDS)
    if not $ok {
        error make {msg: $"eval ($label) did not complete inside the provider budget"}
    }
}
