#!/opt/homebrew/bin/nu
# deploy-brain.nu — build + kill & deploy + verify for the agent-brain service.
#
# The fork's build-install.nu and the bot's deploy-daemon.nu voice, for the
# brain: 1/3 build (Gradle installDist + detekt — CI owns the test tiers),
# 2/3 LaunchAgent restart (bootout + bootstrap = the kill), 3/3 reactive
# verification of /ready. Same contract as the other deploys: the phone never
# sits blind (announce per phase), failures speak LOUD, and the script dies
# honestly instead of false-passing.
#
# Run it from Ghostty (like every deploy): this restart is a brief brain
# outage — /brain, /memory and memory_inject fail loudly while it lasts, and
# the ZCode session's brain-mcp plugin reconnects after it. The build runs
# BEFORE the restart, so the old bits serve until the swap.
#
# The verify wait is the fleet's retry arm for a pull-only signal
# (lib/retry.nu): an HTTP endpoint has no file event, so each failed probe IS
# the event that triggers the next attempt, `job recv --timeout` spaces them,
# and the budget is the hard deadline. No sleep statement anywhere (owner law
# 2026-12-08).
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu *
use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]

export type LabelText = string
export type BaseUrl = string
export type Deadline = duration
export type BudgetSeconds = int
export type ReadyFlag = bool
export type RepoPath = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type StateText = string
export type LogPath = path

const LABEL: LabelText = "com.zcode.agent-brain"
const BASE: BaseUrl = "http://127.0.0.1:8765"
export const READY_DEADLINE: Deadline = 90sec

# The pure core of the wait: retry-probe spends whole seconds, the script's
# deadline is a duration — the conversion is the only arithmetic left.
export def budget-seconds [deadline: Deadline]: nothing -> BudgetSeconds {
    $deadline / 1sec | into int
}

# Probe /ready through retry-probe: a 200 wakes the call, any error is the
# next attempt, and the caller's deadline is the failure signal.
def wait-ready [deadline: Deadline]: nothing -> ReadyFlag {
    let budget: BudgetSeconds = (budget-seconds $deadline)
    retry-probe $budget { http get -m 2sec $"($BASE)/ready" | ignore; true }
}

def main []: nothing -> nothing {
    let repo: RepoPath = ($env.FILE_PWD | path dirname | into string)

    step "building (Gradle daemon)"
    announce "🧠 deploy agent-brain 1/3 — building (installDist + detekt; the build is the long stretch)"
    cd $repo
    let build: ShellRun = (do { ^./gradlew -q :core:installDist detektAll } | complete)
    if $build.exit_code != 0 {
        print -e $build.stderr
        announce-loud "❌ <b>DEPLOY AGENT-BRAIN FAILED</b> — the build (Gradle/detekt) fell over; the brain keeps serving the previous bits"
        die $"the build failed: exit ($build.exit_code)"
    }
    print $build.stdout

    step $"LaunchAgent ($LABEL) — bootout + bootstrap: the kill & deploy"
    announce "🧠 deploy agent-brain 2/3 — service restart (brief /brain and memory outage)"
    bootstrap-agent $repo $LABEL

    step "verification: /ready 200 (deadline 90 s)"
    announce "🧠 deploy agent-brain 3/3 — verification (/ready, deadline 90 s)"
    let ok: ReadyFlag = (wait-ready $READY_DEADLINE)
    if not $ok {
        print -e "✗ the brain did not come back — last words:"
        let state: StateText = (do { ^launchctl print $"gui/(user-id)/($LABEL)" } | complete | get stdout)
        print $state
        let err_log: LogPath = ($nu.home-dir | path join "Library/Logs/agent-brain.log")
        for line in (tail-lines $err_log 5) {
            print -e $line
        }
        announce-loud "❌ <b>DEPLOY AGENT-BRAIN FAILED</b> — /ready did not answer within 90 s; check the deploy log and ~/Library/Logs/agent-brain.log"
        exit 1
    }
    announce-loud "🔥 <b>DEPLOY AGENT-BRAIN COMPLETE</b> — /ready 200; rag_query and memory serving the new bits"
    print 'done. Brain redeployed: /ready 200 on the fresh bits.'
    print 'Health: nu scripts/health-check.nu (8 layers) · drills: ops/drills/.'
}
