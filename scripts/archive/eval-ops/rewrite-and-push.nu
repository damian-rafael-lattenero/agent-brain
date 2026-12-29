#!/opt/homebrew/bin/nu
# rewrite-and-push.nu — the whole protocol for ONE repository, in order, and
# never past a failed step:
#   1. a clean tree, the branch neither ahead of nor behind GitHub
#   2. a fresh bundle of everything the repository holds now, verified
#   3. the messages rewritten (git-rewrite-messages.nu); the original tip
#      stays on a backup branch that is never pushed
#   4. an independent proof against that backup: same number of commits, same
#      trees in order, same number of parents per commit, identical content at
#      the two tips
#   5. the push, leased on the exact commit GitHub held at step 1 — if GitHub
#      moved in between, nothing is pushed
#   6. GitHub confirmed to hold the new tip
# Nothing is pushed when any step fails.
#
# Usage:
#   nu rewrite-and-push.nu <repo> <branch> <translated.json> <bundles-dir>

# The lines a git command prints.
def lines-of [root: string, args: list<string>]: nothing -> list<string> {
    do { ^git -C $root ...$args } | complete | get stdout | ansi strip | lines
}

# A run that must succeed: its trimmed stdout, or an error that names the command.
def must [root: string, args: list<string>]: nothing -> string {
    let r: record = (do { ^git -C $root ...$args } | complete)
    if $r.exit_code != 0 {
        error make {msg: ('git ' + ($args | first 2 | str join ' ') + ' failed: ' + ($r.stderr | ansi strip | str trim))}
    }
    $r.stdout | str trim
}

# Stop before anything is pushed.
def abort [message: string]: nothing -> nothing {
    print $"ABORT - nothing pushed: ($message)"
    exit 1
}

# One series of a history, oldest first.
def series [root: string, ref: string, format: string]: nothing -> list<string> {
    lines-of $root ([log --topo-order --reverse ('--format=' + $format)] | append [ref])
}

def main [repo: path, branch: string, translated: path, bundles: path]: nothing -> nothing {
    const TOOL: string = '/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/git-rewrite-messages.nu'
    const HOME_PREFIX: string = '/Users/lattenero/'
    const BACKUP: string = 'backup/pre-english-20261126'
    let root: string = ($repo | path expand | into string)
    let name: string = ($root | str replace -a $HOME_PREFIX '' | str replace -a '/' '__')
    let remote: string = ('origin/' + $branch)
    print $"== ($name)"
    must $root [fetch origin --quiet]
    # 1. clean and level with GitHub
    if (not ((must $root [status --porcelain]) | is-empty)) { abort ($name + ' has uncommitted changes') }
    let level: list<string> = (must $root [rev-list --left-right --count ($branch + '...' + $remote)] | split row "\t")
    if (($level | first | str trim) != '0') or (($level | last | str trim) != '0') { abort ($name + ' is not level with GitHub: ' + ($level | str join '/')) }
    let held: string = (must $root [rev-parse $remote])
    print $"   1. clean, level with GitHub at ($held | str substring 0..7)"
    # 2. a fresh bundle
    mkdir $bundles
    let bundle: string = ($bundles | path expand | into string | path join ($name + '.pre-rewrite.bundle'))
    must $root [bundle create $bundle --all]
    must $root [bundle verify $bundle]
    print '   2. fresh bundle created and verified'
    # 3. the rewrite
    let rewrite: record = (do { nu $TOOL $root $branch $BACKUP $translated } | complete)
    print ($rewrite.stdout | str trim | lines | each {|l| '   3. ' + $l } | str join "\n")
    if $rewrite.exit_code != 0 {
        print ($rewrite.stderr | ansi strip | lines | last 6 | each {|l| '      ' + $l } | str join "\n")
        abort 'the rewrite refused'
    }
    # 4. the independent proof
    let trees: bool = ((series $root $BACKUP '%T') == (series $root $branch '%T'))
    let parents: bool = ((series $root $BACKUP '%P' | each {|l| $l | split row ' ' | length }) == (series $root $branch '%P' | each {|l| $l | split row ' ' | length }))
    let sameTips: record = (do { ^git -C $root diff --quiet $BACKUP $branch } | complete)
    if (not $trees) { abort 'the trees in order differ' }
    if (not $parents) { abort 'the parents per commit differ' }
    if $sameTips.exit_code != 0 { abort 'the content at the two tips differs' }
    print '   4. proof: same trees in order, same parents per commit, identical content at the tips'
    # 5. the leased push
    must $root [fetch origin --quiet]
    if ((must $root [rev-parse $remote]) != $held) { abort 'GitHub moved since step 1' }
    let push: record = (do { ^git -C $root push ('--force-with-lease=' + $branch + ':' + $held) origin $branch } | complete)
    if $push.exit_code != 0 {
        print ($push.stderr | ansi strip | lines | last 6 | each {|l| '      ' + $l } | str join "\n")
        abort 'GitHub refused the push'
    }
    print '   5. pushed with the lease'
    # 6. GitHub holds the new tip
    let now: string = (must $root [rev-parse $branch])
    let onGithub: string = (must $root [ls-remote origin ('refs/heads/' + $branch)] | split row "\t" | first)
    if ($onGithub | str trim) != $now { abort 'GitHub does not hold the new tip' }
    print $"   6. GitHub holds ($now | str substring 0..7) — the old tip ($held | str substring 0..7) stays on ($BACKUP), local only"
}
