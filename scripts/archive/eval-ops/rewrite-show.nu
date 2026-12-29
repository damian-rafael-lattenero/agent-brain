#!/opt/homebrew/bin/nu
# rewrite-show.nu — the rewritten messages as they are on a branch now. The
# backup branch and the rewritten branch hold the same trees in the same
# order (rewrite-and-push.nu proved it), so the i-th commit of one is the
# i-th commit of the other: each translated hash is looked up in the backup
# and its message is read from the rewritten branch, then compared with the
# translation it was asked for. GitHub's tip is compared with the local one.
#
# Usage:
#   nu rewrite-show.nu <repo> <branch> <backup> <translated.json>

# The lines a git command prints.
def lines-of [root: string, args: list<string>]: nothing -> list<string> {
    do { ^git -C $root ...$args } | complete | get stdout | ansi strip | lines
}

def main [repo: path, branch: string, backup: string, translated: path]: nothing -> nothing {
    let root: string = ($repo | path expand | into string)
    let before: list<string> = (lines-of $root [log --topo-order --reverse '--format=%H' $backup])
    let after: list<string> = (lines-of $root [log --topo-order --reverse '--format=%H' $branch])
    let maps: any = (open --raw $translated | from json)
    let github: string = (lines-of $root [ls-remote origin ('refs/heads/' + $branch)] | first | split row "\t" | first | str trim)
    let local: string = (lines-of $root [rev-parse $branch] | first | str trim)
    print $"== ($repo | path basename): GitHub ($github | str substring 0..7), local ($local | str substring 0..7), ($before | length) commits, ($maps | columns | length) messages rewritten"
    if ($github | str substring 0..7) != ($local | str substring 0..7) { print '   MISMATCH: GitHub and the local branch differ' }
    $maps | transpose sha wanted | each {|r|
        let at: any = ($before | enumerate | where {|it| $it.item == $r.sha } | first)
        let onBranch: string = (lines-of $root [log -1 '--format=%B' ($after | get $at.index)] | str join "\n" | str trim)
        let same: bool = ($onBranch == ($r.wanted | str trim))
        print ('   [' + (if $same { 'as intended' } else { 'DIFFERS FROM THE TRANSLATION FILE' }) + '] ' + (($onBranch | str replace -a -r '\s*\n\s*' ' / ') | str substring 0..170))
    }
}
