#!/Users/lattenero/.local/bin/nu-nightly
# The unit's gate: full test suite + detekt, one receipt. Exit nonzero on failure.
type Completed = record<exit_code: int, stdout: string, stderr: string>

def main []: nothing -> nothing {
    cd /Users/lattenero/Projects/agent-brain
    let r: Completed = (do { ./gradlew test detekt --console=plain } | complete)
    let out: string = ($r.stdout + $r.stderr)
    print $"exit: ($r.exit_code)"
    print ($out | ^tail -n 30)
    if $r.exit_code != 0 { exit 1 }
}
