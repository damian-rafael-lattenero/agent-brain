#!/opt/homebrew/bin/nu
# rewrite-drill.nu — proves git-rewrite-messages.nu on a throwaway clone before
# it touches a real repository. Clones <repo> into a fresh directory under
# /tmp, replaces the message of every 50th commit with a drilled one, and
# checks the result against the clone's own backup on seven points: same
# number of commits, same trees in order, same number of parents per commit,
# same author and committer dates, the drilled message exactly where it was
# asked and every other message byte-identical, the two tips with identical
# content, a clean working tree. Nothing outside /tmp is written.
#
# Usage:
#   nu rewrite-drill.nu /path/to/repo /path/to/git-rewrite-messages.nu

# The lines a git command prints.
def lines-of [root: string, args: list<string>]: nothing -> list<string> {
    do { ^git -C $root ...$args } | complete | get stdout | ansi strip | lines
}

# One series of a history, oldest first: commit count, trees, parents, dates.
def series [root: string, ref: string, format: string]: nothing -> list<string> {
    lines-of $root ([log --topo-order --reverse ('--format=' + $format)] | append [ref])
}

def main [repo: path, tool: path]: nothing -> nothing {
    let src: string = ($repo | path expand | into string)
    let scratch: string = (^mktemp -d /tmp/rewrite-drill.XXXXXX | str trim)
    let clone: string = ($scratch | path join 'clone')
    ^git clone --quiet $src $clone
    let commits: list<string> = (lines-of $clone [log --reverse '--format=%H' master])
    let picks: list<string> = ($commits | enumerate | where {|it| ($it.index mod 50) == 4 } | get item)
    let drilled: record = ($picks | reduce --fold {} {|c, acc|
        $acc | insert $c ('DRILL ' + ($c | str substring 0..7) + "\n\nA drilled replacement message.")
    })
    let mapFile: string = ($scratch | path join 'messages.json')
    $drilled | to json | save --force $mapFile
    print $"clone of ($repo | path basename) with ($commits | length) commits in ($scratch); drilling ($picks | length) messages"
    let run: record = (do { nu $tool $clone master backup/drill $mapFile } | complete)
    print ($run.stdout | str trim)
    if $run.exit_code != 0 {
        print ($run.stderr | ansi strip | lines | last 8 | str join "\n")
        exit 1
    }
    let old: list<string> = [backup/drill]
    let new: list<string> = [master]
    let subjectsOld: list<string> = (lines-of $clone ([log --topo-order --reverse '--format=%H%x09%s'] | append $old))
    let subjectsNew: list<string> = (lines-of $clone ([log --topo-order --reverse '--format=%H%x09%s'] | append $new))
    let messagesOk: bool = ($subjectsOld | zip $subjectsNew | all {|pair|
        let x: list<string> = ($pair.0 | split row "\t")
        let y: list<string> = ($pair.1 | split row "\t")
        # An empty subject leaves no second field: read it as optional.
        if (($x | first) in $picks) {
            ($y | get -o 1 | default '') | str starts-with 'DRILL '
        } else {
            ($x | get -o 1 | default '') == ($y | get -o 1 | default '')
        }
    })
    let quiet: record = (do { ^git -C $clone diff --quiet backup/drill master } | complete)
    let checks: list<any> = [
        {name: 'same number of commits', ok: ((series $clone 'backup/drill' '%H' | length) == (series $clone 'master' '%H' | length))}
        {name: 'same trees in order', ok: ((series $clone 'backup/drill' '%T') == (series $clone 'master' '%T'))}
        {name: 'same parents per commit', ok: ((series $clone 'backup/drill' '%P' | each {|l| $l | split row ' ' | length }) == (series $clone 'master' '%P' | each {|l| $l | split row ' ' | length }))}
        {name: 'same author dates', ok: ((series $clone 'backup/drill' '%aI') == (series $clone 'master' '%aI'))}
        {name: 'same committer dates', ok: ((series $clone 'backup/drill' '%cI') == (series $clone 'master' '%cI'))}
        {name: 'drilled messages only where asked, every other message identical', ok: $messagesOk}
        {name: 'identical content at the two tips', ok: ($quiet.exit_code == 0)}
        {name: 'clean working tree', ok: ((lines-of $clone [status --porcelain]) | is-empty)}
    ]
    $checks | each {|c| print ((if $c.ok { 'PASS  ' } else { 'FAIL  ' }) + $c.name) }
    let failed: int = ($checks | where {|c| not $c.ok } | length)
    print (if $failed == 0 { 'DRILL PASSED' } else { 'DRILL FAILED: ' + ($failed | into string) + ' checks' })
    if $failed > 0 { exit 1 }
}
