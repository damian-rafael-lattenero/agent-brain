#!/Users/lattenero/.local/bin/nu-nightly
# colima-watchdog.nu — keeps the colima VM UP.
# launchd calls it at every login (RunAtLoad) and every 2 minutes
# (StartInterval): if colima is down it starts it; if up it exits 0
# untouched. The process is launchd's, not ZCode's: the VM survives app
# restarts (the AGENTS.md rule "processes that must survive ZCode" — colima
# NEVER from a ZCode session, measured 3/11/2026).
#
# aliases: strict

export type ColimaBin = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type ErrText = string
export type BriefText = string

const COLIMA: ColimaBin = "/opt/homebrew/bin/colima"

# The operator's one line: the LAST three stderr lines, joined.
export def failure-brief [errText: ErrText]: nothing -> BriefText {
    $errText | lines | last 3 | str join ' | '
}

def main []: nothing -> nothing {
    let st: ShellRun = (run-external $COLIMA "status" | complete)
    if $st.exit_code == 0 {
        exit 0
    }
    print "colima down; starting..."
    let up: ShellRun = (run-external $COLIMA "start" | complete)
    if $up.exit_code == 0 {
        print "colima ✓"
    } else {
        print $"colima start failed: (failure-brief $up.stderr)"
        exit 1
    }
}
