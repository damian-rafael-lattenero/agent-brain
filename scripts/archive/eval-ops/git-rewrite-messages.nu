#!/opt/homebrew/bin/nu
# git-rewrite-messages.nu — replace commit messages along a branch without a
# shell and without touching one byte of content: each commit is rebuilt over
# its OWN tree with the message the map gives for its hash, or its original
# message when the map has none; author, committer, dates and the number of
# parents stay. Every rebuilt commit is checked BEFORE the branch moves — same
# tree, same parents count, same identity, the message that was asked for —
# and the original tip is kept on a backup branch. Merges are kept: a commit's
# parents are replaced by their own rebuilt versions.
#
# Usage:
#   nu git-rewrite-messages.nu <repo> <branch> <backup-branch> <messages.json>
# messages.json maps an old commit hash to its new message:
#   { "<40-char hash>": "new subject\n\nnew body", ... }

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

# The commit rebuilt over its own tree with a new message and new parents.
def rebuild [root: string, c: string, parents: list<string>, message: string]: nothing -> string {
    let tree: string = (must $root [rev-parse ($c + '^{tree}')])
    let flags: list<string> = ($parents | each {|p| [-p $p] } | flatten)
    let identity: record = {
        GIT_AUTHOR_NAME: (field $root $c '%an'),
        GIT_AUTHOR_EMAIL: (field $root $c '%ae'),
        GIT_AUTHOR_DATE: (field $root $c '%aI'),
        GIT_COMMITTER_NAME: (field $root $c '%cn'),
        GIT_COMMITTER_EMAIL: (field $root $c '%ce'),
        GIT_COMMITTER_DATE: (field $root $c '%cI'),
    }
    with-env $identity { $message | ^git -C $root commit-tree $tree ...$flags } | str trim
}

# Whether a rebuilt commit is its original with only the message replaced.
def faithful? [root: string, old: string, new: string, wanted: string]: nothing -> bool {
    let sameTree: bool = ((must $root [rev-parse ($old + '^{tree}')]) == (must $root [rev-parse ($new + '^{tree}')]))
    let oldParents: list<string> = (field $root $old '%P' | split row ' ')
    let newParents: list<string> = (field $root $new '%P' | split row ' ')
    let sameShape: bool = (($oldParents | length) == ($newParents | length))
    let fields: list<string> = ['%an' '%ae' '%aI' '%cn' '%ce' '%cI']
    let sameIdentity: bool = ($fields | all {|f| (field $root $old $f) == (field $root $new $f) })
    let sameMessage: bool = ((field $root $new '%B') == ($wanted | str trim))
    [$sameTree $sameShape $sameIdentity $sameMessage] | all {|x| $x }
}

def main [repo: path, branch: string, backup: string, messages: path]: nothing -> nothing {
    let root: string = ($repo | path expand | into string)
    let map: any = (open --raw $messages | from json)
    let tip: string = (must $root [rev-parse $branch])
    let commits: list<string> = (must $root [rev-list --reverse --topo-order $branch] | lines)
    print $"($repo | path basename): ($commits | length) commits on ($branch); ($map | columns | length) messages to replace"
    let walk: record = ($commits | reduce --fold {done: {}, pairs: []} {|c, acc|
        let wanted: string = ($map | get -o $c | default (field $root $c '%B'))
        let parents: list<string> = (field $root $c '%P' | split row ' ' | where {|p| not ($p | is-empty) } | each {|p|
            $acc.done | get -o $p | default $p
        })
        let new: string = (rebuild $root $c $parents $wanted)
        {done: ($acc.done | insert $c $new), pairs: ($acc.pairs | append {old: $c, new: $new, wanted: $wanted})}
    })
    let tipNew: string = ($walk.done | get -o $tip | default '')
    let bad: list<any> = ($walk.pairs | where {|p| not (faithful? $root $p.old $p.new $p.wanted) })
    if ($bad | is-not-empty) or ($tipNew | is-empty) {
        print $"ABORT: ($bad | length) rebuilt commits are not their original with only the message replaced; ($branch) untouched"
        exit 1
    }
    must $root [branch $backup $branch]
    must $root [update-ref ('refs/heads/' + $branch) $tipNew]
    must $root [reset -q]
    print $"PASS: ($walk.pairs | length) commits rebuilt, each equal to its original in tree, parents count and identity"
    print $"original tip ($tip | str substring 0..7) kept on ($backup); ($branch) now ($tipNew | str substring 0..7)"
}
