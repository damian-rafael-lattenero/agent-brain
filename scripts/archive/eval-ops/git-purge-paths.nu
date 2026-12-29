#!/opt/homebrew/bin/nu
# git-purge-paths.nu — remove paths from every commit of a branch without a
# shell, losing nothing else: each commit is rebuilt over its own tree minus
# the paths, keeping its message, author, committer and dates. Every rebuilt
# commit is checked against its original BEFORE the branch moves; the original
# tip is kept on a backup branch. The working tree is never touched — the
# paths stay on disk and become untracked.
#
# Usage:
#   nu git-purge-paths.nu <repo> <branch> <backup-branch> <path> [<path>...]

type Run = record<exit_code: int, stdout: string, stderr: string>

# One external run, its streams and exit code as values.
def git [root: string, args: list<string>]: nothing -> Run {
    do { ^git -C $root ...$args } | complete
}

# A run that must succeed: its trimmed stdout, or an error that names the command.
def must [root: string, args: list<string>]: nothing -> string {
    let r: Run = (git $root $args)
    if $r.exit_code != 0 {
        error make {msg: ('git ' + ($args | first 2 | str join ' ') + ' failed: ' + ($r.stderr | str trim))}
    }
    $r.stdout | str trim
}

# One field of a commit, as git prints it.
def field [root: string, c: string, f: string]: nothing -> string {
    must $root [log -1 ('--format=' + $f) $c]
}

# The commit rebuilt over its tree minus the dropped paths, with its parent replaced.
def rebuild [root: string, c: string, parent: string, drop: list<string>, index: string]: nothing -> string {
    let tree: string = (with-env {GIT_INDEX_FILE: $index} {
        ^git -C $root read-tree ($c + '^{tree}')
        $drop | each {|f| ^git -C $root update-index --force-remove $f }
        ^git -C $root write-tree
    } | str trim)
    let parents: list<string> = (if ($parent | is-empty) { [] } else { [-p $parent] })
    let identity: record = {
        GIT_AUTHOR_NAME: (field $root $c '%an'),
        GIT_AUTHOR_EMAIL: (field $root $c '%ae'),
        GIT_AUTHOR_DATE: (field $root $c '%aI'),
        GIT_COMMITTER_NAME: (field $root $c '%cn'),
        GIT_COMMITTER_EMAIL: (field $root $c '%ce'),
        GIT_COMMITTER_DATE: (field $root $c '%cI'),
    }
    let message: string = (field $root $c '%B')
    with-env $identity { $message | ^git -C $root commit-tree $tree ...$parents } | str trim
}

# Whether a rebuilt commit differs from its original by the dropped paths only.
def faithful? [root: string, old: string, new: string, drop: list<string>]: nothing -> bool {
    let changes: list<string> = (must $root [diff --name-status $old $new] | lines)
    let onlyDropped: bool = ($changes | all {|l|
        let parts: list<string> = ($l | split row "\t")
        (($parts | first) == 'D') and (($parts | last) in $drop)
    })
    let fields: list<string> = ['%an' '%ae' '%aI' '%cn' '%ce' '%cI' '%B']
    let same: bool = ($fields | all {|f| (field $root $old $f) == (field $root $new $f) })
    $onlyDropped and $same
}

def main [repo: path, branch: string, backup: string, ...drop: string]: nothing -> nothing {
    const INDEX: string = '/tmp/git-purge-index'
    let root: string = ($repo | path expand | into string)
    let tip: string = (must $root [rev-parse $branch])
    let commits: list<string> = (must $root [rev-list --reverse $branch] | lines)
    print $"($repo | path basename): ($commits | length) commits on ($branch); dropping ($drop | str join ', ')"
    let walk: record = ($commits | reduce --fold {parent: '', pairs: []} {|c, acc|
        let new: string = (rebuild $root $c $acc.parent $drop $INDEX)
        {parent: $new, pairs: ($acc.pairs | append {old: $c, new: $new})}
    })
    let bad: list<any> = ($walk.pairs | where {|p| not (faithful? $root $p.old $p.new $drop) })
    if ($bad | is-not-empty) {
        print $"ABORT: ($bad | length) rebuilt commits differ by more than the dropped paths; ($branch) untouched"
        exit 1
    }
    must $root [branch $backup $branch]
    must $root [update-ref ('refs/heads/' + $branch) $walk.parent]
    must $root [reset -q]
    print $"PASS: ($walk.pairs | length) commits rebuilt, each equal to its original minus the dropped paths"
    print $"original tip ($tip | str substring 0..7) kept on ($backup); ($branch) now ($walk.parent | str substring 0..7)"
}
