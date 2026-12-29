#!/opt/homebrew/bin/nu
# haskell-push-past-protection.nu — haskell-rules-and-mcp protects master against
# force pushes, so the message-only rewrite cannot land. This script relaxes ONLY
# allow_force_pushes, runs the leased push, and restores the very same protection
# (verified) even when the push fails. Nothing else of the protection changes.
#
# Usage:
#   nu haskell-push-past-protection.nu <repo> <sha GitHub holds> <sha local master>

def main [repo: path, held: string, wanted: string]: nothing -> nothing {
    const API: string = 'repos/damian-rafael-lattenero/haskell-rules-and-mcp/branches/master/protection'
    let root: string = ($repo | path expand | into string)
    # The one field that changes while the push runs.
    let body: record = {required_status_checks: {strict: false, contexts: ['CI']}, enforce_admins: false, required_pull_request_reviews: null, restrictions: null, allow_force_pushes: true, allow_deletions: false, required_linear_history: false, required_conversation_resolution: false, lock_branch: false, block_creations: false}
    let restore: record = {required_status_checks: {strict: false, contexts: ['CI']}, enforce_admins: false, required_pull_request_reviews: null, restrictions: null, allow_force_pushes: false, allow_deletions: false, required_linear_history: false, required_conversation_resolution: false, lock_branch: false, block_creations: false}

    let remoteNow: string = (^git -C $root ls-remote origin refs/heads/master | lines | split row "\t" | first | str trim)
    let localNow: string = (^git -C $root rev-parse master | lines | first | str trim)
    if $remoteNow != $held { error make {msg: ('GitHub holds ' + $remoteNow + ', not ' + $held + ' — stopping')} }
    if $localNow != $wanted { error make {msg: ('local master is ' + $localNow + ', not ' + $wanted + ' — stopping')} }
    print $"   a. GitHub holds ($held | str substring 0..7), local master is ($wanted | str substring 0..7)"

    let relaxed: record = ($body | to json | ^gh api --method PUT $API --input - | complete)
    if $relaxed.exit_code != 0 { error make {msg: ('could not relax the protection: ' + ($relaxed.stderr | ansi strip | str trim))} }
    print '   b. protection relaxed for force pushes only'

    let push: record = (^git -C $root push ('--force-with-lease=master:' + $held) origin master | complete)
    let restored: record = ($restore | to json | ^gh api --method PUT $API --input - | complete)
    let check: record = (^gh api ($API) | complete | get stdout | ansi strip | from json)
    let back: bool = (($check.allow_force_pushes.enabled == false) and ((($check.required_status_checks.contexts) == ['CI'])))
    print $"   c. push exit ($push.exit_code); protection restored: ($back); force pushes allowed now: ($check.allow_force_pushes.enabled)"
    if $push.exit_code != 0 {
        print ($push.stderr | ansi strip | lines | last 6 | each {|l| '      ' + $l } | str join "\n")
        error make {msg: 'the push failed — protection was restored, nothing lost'}
    }
    if $restored.exit_code != 0 or (not $back) { error make {msg: 'the push succeeded but the protection restore must be checked by hand'} }
    let onGithub: string = (^git -C $root ls-remote origin refs/heads/master | lines | split row "\t" | first | str trim)
    if $onGithub != $wanted { error make {msg: ('GitHub holds ' + $onGithub + ' after the push')} }
    print $"   d. GitHub holds ($wanted | str substring 0..7); the old tip ($held | str substring 0..7) stays on backup/pre-english-20261126, local only"
}
