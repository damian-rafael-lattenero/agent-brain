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
# The verify wait is the waiting law's DEFAULT pattern (KB reactive-jobs.md
# Pattern 3): the probe loop lives INSIDE a job (the thread blocks on the
# HTTP retries — justified polling, an HTTP endpoint has no file event), the
# main thread blocks on the mailbox, and `job recv --timeout` is the deadline
# that speaks failure. Zero busy-wait on the main thread.
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu *

export type LabelText = string
export type BaseUrl = string
export type Deadline = duration
export type ReadyFlag = bool
export type ProbeFlag = bool
export type RepoPath = string
export type JobId = int
export type ProbeTries = int
export type ProbeSpacing = duration
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type StateText = string
export type LogPath = path

const LABEL: LabelText = "com.zcode.agent-brain"
const BASE: BaseUrl = "http://127.0.0.1:8765"
export const READY_TRIES: ProbeTries = 90
export const PROBE_SPACING: ProbeSpacing = 500ms
export const READY_DEADLINE: Deadline = 90sec

# The probe's own worst case: tries x spacing must fit INSIDE the deadline the
# main thread waits on, or a live job is killed and reported as "not ready".
export def probe-budget [tries: ProbeTries, spacing: ProbeSpacing]: nothing -> Deadline {
    $tries * $spacing
}

# Probe /ready in a bounded retry loop INSIDE a job; success wakes the main
# thread via the mailbox. The job's 90 x 500ms covers a cold JVM with margin
# and still fits the outer recv deadline, which is the failure signal if the
# job never sends.
def wait-ready [deadline: Deadline]: nothing -> ReadyFlag {
    let waiter: JobId = (job spawn {
        mut up: ReadyFlag = false
        for _ in 1..$READY_TRIES {
            let ok: ProbeFlag = (try { http get -m 2sec $"($BASE)/ready" | ignore; true } catch { false })
            if $ok {
                $up = true
                break
            }
            sleep $PROBE_SPACING
        }
        if $up { 'ready' | job send 0 }
    })
    let ok: ReadyFlag = (try { job recv --timeout $deadline; true } catch { false })
    try { job kill $waiter } catch { }
    $ok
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
    announce-loud "🧠 <b>DEPLOY AGENT-BRAIN COMPLETE</b> — /ready 200; rag_query and memory serving the new bits"
    print 'done. Brain redeployed: /ready 200 on the fresh bits.'
    print 'Health: nu scripts/health-check.nu (8 layers) · drills: ops/drills/.'
}
