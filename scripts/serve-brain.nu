#!/Users/lattenero/.local/bin/nu-nightly
# serve-brain.nu — the LaunchAgent's door to agent-brain.
#
# launchd owns this process, NOT the ZCode app: the brain must survive an app
# restart (the Telegram /brain /memory commands and memory_inject depend on it).
# Postgres lives in colima; when it is down the wrapper exits 75 (EX_TEMPFAIL)
# and launchd retries on its ThrottleInterval instead of crash-looping against
# a database that is not there yet.
#
# aliases: strict

export type PgHost = string
export type PgPort = int
export type BinPath = string
export type KeyPath = path
export type ApiKey = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type KeyRelay = record<set: bool, key: ApiKey>

const PG_HOST: PgHost = "127.0.0.1"
const PG_PORT: PgPort = 5433
const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: KeyPath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

# The secret file's payload, parsed once: trimmed, and a blank file means
# UNSET — an empty key would make the remote embedder construct broken.
export def key-relay [raw: ApiKey]: nothing -> KeyRelay {
    let key: ApiKey = ($raw | str trim)
    {set: (not ($key | is-empty)), key: $key}
}

# JUDGE_API_KEY and OPENCODE_API_KEY: the openai chat/judge legs and the
# Qwen embedding leg all use the OpenCode key. The secret lives in a local
# file so the launchd plist never carries it. A missing or blank file leaves
# both variables unset; optional legs degrade, while a configured remote
# embedder refuses to construct without its key.
#
# The assignment happens in MAIN, not in a def: a def's scope does not leak
# `$env` to its caller (measured 7/12 — launchd started the brain without the
# key and the remote embedder refused to construct; the old load-key looked
# set but the exec never saw it).
def read-key [key_file: KeyPath]: nothing -> KeyRelay {
    if not ($key_file | path exists) { return {set: false, key: ''} }
    key-relay (open --raw $key_file)
}

def main []: nothing -> nothing {
    let probe: ShellRun = (^/usr/bin/nc -z $PG_HOST $PG_PORT | complete)
    if $probe.exit_code != 0 {
        print $"agent-brain: Postgres ($PG_HOST):($PG_PORT) is down; waiting for colima + make up"
        exit 75
    }
    let relay: KeyRelay = (read-key $KEY_FILE)
    if $relay.set {
        $env.JUDGE_API_KEY = $relay.key
        $env.OPENCODE_API_KEY = $relay.key
    }
    exec $BIN serve
}
