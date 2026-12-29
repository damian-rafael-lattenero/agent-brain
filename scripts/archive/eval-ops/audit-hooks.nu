#!/usr/bin/env nu
# Runs the file hooks BY HAND over the given files — the compensating control
# for work written inside subagent sessions, where no PreToolUse hook fires.
# A hook's verdict here is exactly the verdict it would have given at write time.
#
# Usage: nu audit-hooks.nu <file>...

# One hook verdict over one file.
type Verdict = record<file: string, hook: string, exit: int, says: string>

# What `complete` returns for a fired hook.
type Run = record<stdout: string, stderr: string, exit_code: int>

# The hooks that judge a file being written.
const HOOKS: list<string> = [nushell-typing anti-pattern-lint english-law]

# The hooks hub (the symlinks in ~/.zcode/hooks point here).
const HUB: path = '/Users/lattenero/Scripts/scripts/hooks'

# Fire one hook over one file, as a Write of its whole content.
def fire [hook: string, file: path]: nothing -> Run {
    let payload: string = ({tool_name: Write, session_id: sess_audit, tool_input: {file_path: ($file | into string), content: (open --raw $file)}} | to json -r)
    do { $payload | ^$nu.current-exe --stdin ($HUB | path join $'($hook).nu') } | complete
}

# The verdicts of every hook over every file.
def main [...files: path]: nothing -> table {
    $files | each {|file|
        $HOOKS | each {|hook|
            let run: Run = (fire $hook $file)
            {
                file: ($file | path basename)
                hook: $hook
                exit: $run.exit_code
                says: (($run.stderr | str trim) + ' ' + ($run.stdout | str trim) | str trim | str substring 0..230)
            }
        }
    } | flatten
}
