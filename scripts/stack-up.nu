#!/Users/lattenero/.local/bin/nu-nightly
# stack-up.nu — the END-OF-BOOT orchestrator: when Postgres answers, it
# kickstarts the one-shot agents that ran too early at login (the brain's
# index and the bot's jobs) and finishes.
#
# The launchd pattern, zero sleeps: if pg does not answer it exits 75
# (EX_TEMPFAIL) and the plist (KeepAlive SuccessfulExit=false,
# ThrottleInterval 15) relaunches it until it works. On success it exits 0
# and launchd stops relaunching.
#
# aliases: strict

export type PgHost = string
export type PgPort = int
export type LabelText = string
export type Labels = list<LabelText>
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>

const PG_HOST: PgHost = "127.0.0.1"
const PG_PORT: PgPort = 5433

# The one-shots that fired too early at login: the boot chain's contract.
export const ONE_SHOTS: Labels = [
    "com.zcode.agent-brain-index"
    "com.zcode.bot-recorder"
    "com.zcode.bot-comparator"
    "com.zcode.bot-healer"
    "com.zcode.memory-translate"
]

def kick [label: LabelText]: nothing -> nothing {
    let r: ShellRun = (^/bin/launchctl kickstart $"gui/501/($label)" | complete)
    print $"kick ($label): exit ($r.exit_code)"
}

def main []: nothing -> nothing {
    let probe: ShellRun = (^/usr/bin/nc -z $PG_HOST $PG_PORT | complete)
    if $probe.exit_code != 0 {
        print $"stack-up: pg ($PG_HOST):($PG_PORT) not answering; launchd retries"
        exit 75
    }
    print "stack-up: pg ready; firing the one-shots"
    $ONE_SHOTS | each {|label| kick $label } | ignore
}
