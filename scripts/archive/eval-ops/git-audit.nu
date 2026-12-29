#!/opt/homebrew/bin/nu
# git-audit.nu — every git repository under the roots, local against origin.
#
# Read-only except `git fetch`, which updates the remote-tracking refs and
# never a local branch or a file. Per repository: the current branch, who
# owns the origin, uncommitted entries, stashes, worktrees, an operation left
# in progress, and commit messages that still read as Spanish. Per LOCAL
# branch: ahead and behind its upstream; when the two diverged, whether the
# origin's history is still inside the local one — the mainline's trees in
# order (a message-only rewrite keeps every tree), and every origin tree
# somewhere in the local history. Tags are compared by name and checked for
# pointing into a history no local branch holds.
#
# Usage:
#   nu git-audit.nu [/Users/lattenero/Projects /Users/lattenero/Scripts] --depth 4 --json /tmp/git-audit.json

type Run = record<exit_code: int, stdout: string, stderr: string>

# A Spanish function word or an accent inside a commit message. The ambiguous
# short ones (de, el, la, en, es, con, son, hay) stay out: English uses them too.
const SPANISH: string = '[áéíóúñ¿¡]|\b(del|las|los|para|por|una|pero|muy|sin|sobre|también|hasta|donde|desde|cuando|más|mas|qué|cómo|año|según|así|entonces|porque|aunque|está|esto|todos|todas|cada|entre|hacia|luego|siempre|nunca|aquí|fue|cual)\b'

# One external run, its streams and exit code as values.
def git [root: string, args: list<string>]: nothing -> Run {
    do { ^git -C $root -c core.quotePath=false --no-pager ...$args } | complete
}

# The run's stdout when it succeeded, an empty string otherwise.
def git-ok [root: string, args: list<string>]: nothing -> string {
    let r: Run = (git $root $args)
    if $r.exit_code == 0 { $r.stdout | str trim } else { '' }
}

# The non-empty lines of a text.
def rows [text: string]: nothing -> list<string> {
    $text | lines | where {|l| not ($l | is-empty) }
}

# A text cut to its first [cap] characters, never an out-of-range span.
def cut [text: string, cap: int]: nothing -> string {
    if ($text | str length) > $cap { $text | str substring 0..($cap - 1) } else { $text }
}

# The first verdict whose test holds; the fallback when none does.
def pick [tests: list<bool>, says: list<string>, fallback: string]: nothing -> string {
    let hits: any = ($tests | enumerate | where {|it| $it.item })
    if ($hits | is-empty) { $fallback } else { $says | get ($hits | first | get index) }
}

# Whether [small] opens [big], element for element.
def prefix-of [small: list<string>, big: list<string>]: nothing -> bool {
    if ($small | length) > ($big | length) { false } else { ($big | take ($small | length)) == $small }
}

# The trees of a history, oldest first.
def trees [root: string, args: list<string>]: nothing -> list<string> {
    rows (git-ok $root ([log --reverse '--format=%T'] | append $args))
}

# Who owns a remote: the segment before the repository in its url.
def owner-of [url: string]: nothing -> string {
    let parts: list<string> = ($url | str replace -a ':' '/' | split row /)
    let n: int = ($parts | length)
    if $n >= 2 { $parts | get ($n - 2) } else { '' }
}

# How a diverged local branch still holds the origin's history: the mainline
# trees in order, and every origin tree somewhere (as many times as before).
def history-check [root: string, local: string, origin: string]: nothing -> string {
    let mainKept: bool = (prefix-of (trees $root [--first-parent $origin]) (trees $root [--first-parent $local]))
    let localTrees: list<any> = (trees $root [$local] | uniq --count | rename value local_n)
    let originTrees: list<any> = (trees $root [$origin] | uniq --count | rename value origin_n)
    let joined: any = ($originTrees | join $localTrees value --left)
    let lost: int = ($joined | where {|t|
        (($t | get -o local_n | default 0) < $t.origin_n)
    } | length)
    let extra: int = ((trees $root [$local] | length) - (trees $root [$origin] | length))
    pick [($mainKept and ($lost == 0)) ((not $mainKept) and ($lost == 0))] [
        $"rewritten: every origin commit kept, plus ($extra) new commits"
        'diverged: every origin tree present, mainline order differs'
    ] $"UNSAFE: ($lost) origin trees missing locally"
}

# One local branch against its upstream.
def audit-branch [root: string, b: any]: nothing -> any {
    let name: string = ($b | get -o name | default '')
    let sha: string = ($b | get -o sha | default '')
    let upstream: string = ($b | get -o upstream | default '')
    let base: any = {name: $name, sha: $sha, upstream: $upstream, upstream_sha: '', ahead: 0, behind: 0, kept: ''}
    if ($upstream | is-empty) {
        let holders: list<string> = (rows (git-ok $root [branch -r --contains $sha]) | each {|h| $h | str trim })
        $base | insert verdict (pick [($holders | is-empty)] ['LOCAL ONLY - unpushed'] $"pushed, held by ($holders | first)")
    } else {
        let counts: list<string> = (git-ok $root [rev-list --left-right --count ($name + '...' + $upstream)]) | split row "\t"
        let ahead: int = ($counts | get 0 | into int)
        let behind: int = ($counts | get 1 | into int)
        let kept: string = (if ($ahead > 0 and $behind > 0) { history-check $root $name $upstream } else { '' })
        let verdict: string = (pick [
            ($behind > 0 and ($kept =~ 'UNSAFE'))
            ($ahead > 0 and $behind > 0)
            ($ahead > 0)
            ($behind > 0)
        ] [
            $kept
            $kept
            $"ahead ($ahead) - plain push"
            $"behind ($behind) - fast-forward pull"
        ] 'in sync')
        $base
            | upsert upstream_sha (git-ok $root [rev-parse $upstream])
            | upsert ahead $ahead
            | upsert behind $behind
            | upsert kept $kept
            | upsert verdict $verdict
    }
}

# The origin's tags by name: the commit each one marks.
def remote-tags [root: string]: nothing -> list<any> {
    let lines: list<string> = (rows (git-ok $root [ls-remote --tags origin]))
    let flat: list<any> = ($lines | each {|l| $l | split column "\t" sha ref | first } | each {|r|
        {
            name: ($r.ref | str replace -r '^refs/tags/' '' | str replace -a '^{}' ''),
            commit: $r.sha,
            peeled: ($r.ref | str ends-with '^{}')
        }
    })
    $flat | group-by name | items {|_name, entries|
        let peeled: any = ($entries | where peeled)
        {name: ($entries | first | get name), commit: (if ($peeled | is-empty) { $entries | first | get commit } else { $peeled | first | get commit })}
    }
}

# Every local tag against the origin's tag of the same name.
def audit-tags [root: string]: nothing -> list<any> {
    let remote: list<any> = (remote-tags $root)
    rows (git-ok $root [for-each-ref refs/tags '--format=%(refname:short)%09%(objectname)%09%(*objectname)'])
    | split column "\t" name object peeled
    | each {|t|
        let peeled: string = ($t | get -o peeled | default '')
        let commit: string = (if ($peeled | is-empty) { $t.object } else { $peeled })
        let twin: list<any> = ($remote | where name == $t.name)
        let same: bool = (($twin | is-not-empty) and ($twin.0.commit == $commit))
        let onHistory: bool = (not ((rows (git-ok $root [branch --contains $commit]) | is-empty)))
        {
            name: $t.name,
            local: $commit,
            remote: (if ($twin | is-empty) { '' } else { $twin.0.commit }),
            verdict: (pick [($twin | is-empty) $same (not $onHistory)] [
                'local-only'
                'same'
                'differs - ORPHAN: marks a commit no local branch holds'
            ] 'differs - needs a forced tag push')
        }
    }
}

# One repository, whole.
def audit-repo [root: string]: nothing -> any {
    let remotes: list<string> = (rows (git-ok $root [remote]))
    let hasOrigin: bool = ('origin' in $remotes)
    let fetch: Run = (if $hasOrigin { git $root [fetch origin --quiet] } else { {exit_code: 0, stdout: '', stderr: ''} })
    let headBranch: string = (git-ok $root [rev-parse --abbrev-ref HEAD])
    let head: string = (if $headBranch == 'HEAD' { 'DETACHED@' + (git-ok $root [rev-parse --short HEAD]) } else { $headBranch })
    let status: Run = (git $root [status --porcelain=v1])
    let dirty: list<string> = ($status.stdout | lines | where {|l| not ($l | is-empty) })
    let stashes: int = (rows (git-ok $root [stash list]) | length)
    let gitdir: string = (git-ok $root [rev-parse --absolute-git-dir])
    let markers: list<string> = ([rebase-merge rebase-apply MERGE_HEAD CHERRY_PICK_HEAD REVERT_HEAD BISECT_LOG index.lock filter-repo] | where {|m|
        $gitdir | path join $m | path exists
    })
    let replaces: int = (rows (git-ok $root [for-each-ref refs/replace refs/original '--format=%(refname)']) | length)
    let subjects: list<string> = (rows (git-ok $root [log --branches '--format=%H%x09%s']))
    let spanish: list<string> = ($subjects | where {|s| $s =~ $SPANISH })
    let branches: list<any> = (rows (git-ok $root [for-each-ref refs/heads '--format=%(refname:short)%09%(objectname)%09%(upstream:short)'])
        | split column "\t" name sha upstream
        | each {|b| audit-branch $root $b })
    let tags: list<any> = (if $hasOrigin { audit-tags $root } else { [] })
    let remoteBranches: list<string> = (rows (git-ok $root [for-each-ref refs/remotes/origin '--format=%(refname:short)'])
        | where {|r| $r != 'origin/HEAD' }
        | each {|r| $r | str replace -r '^origin/' '' })
    let localNames: list<string> = ($branches | get name)
    let remoteOnly: list<string> = ($remoteBranches | where {|r| $r not-in $localNames })
    let worktrees: int = ((rows (git-ok $root [worktree list --porcelain]) | where {|l| $l | str starts-with 'worktree ' } | length) - 1)
    let verdicts: list<string> = ($branches | get verdict)
    let tagVerdicts: list<string> = ($tags | get verdict)
    let flags: list<string> = ([
        (if $fetch.exit_code != 0 { 'FETCH FAILED: ' + (cut ($fetch.stderr | str trim) 160) } else { '' })
        (if ($verdicts | any {|v| $v =~ 'UNSAFE' }) { 'UNSAFE divergence' } else { '' })
        (if ($verdicts | any {|v| $v =~ '^rewritten' }) { 'NEEDS FORCE-PUSH (rewrite verified)' } else { '' })
        (if ($verdicts | any {|v| $v =~ '^diverged' }) { 'DIVERGED (needs a look)' } else { '' })
        (if ($verdicts | any {|v| $v =~ 'plain push' }) { 'unpushed commits' } else { '' })
        (if ($verdicts | any {|v| $v =~ 'LOCAL ONLY' }) { 'unpushed branch' } else { '' })
        (if ($verdicts | any {|v| $v =~ 'fast-forward' }) { 'behind origin' } else { '' })
        (if ($dirty | is-not-empty) { $'DIRTY ($dirty | length)' } else { '' })
        (if $stashes > 0 { $'STASHES ($stashes)' } else { '' })
        (if ($markers | is-not-empty) { 'IN PROGRESS: ' + ($markers | str join ',') } else { '' })
        (if $replaces > 0 { $'replace or original refs ($replaces)' } else { '' })
        (if ($spanish | is-not-empty) { $'SPANISH MESSAGES ($spanish | length)' } else { '' })
        (if ($tagVerdicts | any {|v| $v =~ 'differs' }) { 'TAGS differ' } else { '' })
        (if ($tagVerdicts | any {|v| $v =~ 'local-only' }) { 'TAGS unpushed' } else { '' })
        (if $worktrees > 0 { $'worktrees ($worktrees)' } else { '' })
        (if ($remoteOnly | is-not-empty) { $'remote-only branches ($remoteOnly | length)' } else { '' })
    ] | where {|f| not ($f | is-empty) })
    {
        root: $root,
        kind: 'repo',
        head: $head,
        owner: (owner-of (git-ok $root [remote get-url origin])),
        dirty: ($dirty | length),
        dirty_sample: ($dirty | first 8),
        stashes: $stashes,
        ongoing: $markers,
        replaces: $replaces,
        spanish: ($spanish | length),
        spanish_sample: ($spanish | first 5),
        branches: $branches,
        tags: $tags,
        worktrees: $worktrees,
        remote_only: ($remoteOnly | length),
        remote_only_sample: ($remoteOnly | first 6),
        fetch: (if $fetch.exit_code == 0 { 'ok' } else { 'FAILED' }),
        flags: ($flags | str join '; '),
        error: ''
    }
}

# A linked worktree: where it points and whether it holds uncommitted work.
def audit-worktree [d: string]: nothing -> any {
    let root: string = ($d | path dirname)
    let status: Run = (git $root [status --porcelain=v1])
    let dirty: list<string> = ($status.stdout | lines | where {|l| not ($l | is-empty) })
    {
        root: $root,
        kind: 'worktree',
        head: (git-ok $root [rev-parse --abbrev-ref HEAD]),
        owner: '',
        dirty: ($dirty | length),
        dirty_sample: ($dirty | first 8),
        stashes: 0,
        ongoing: [],
        replaces: 0,
        spanish: 0,
        spanish_sample: [],
        branches: [],
        tags: [],
        worktrees: 0,
        remote_only: 0,
        remote_only_sample: [],
        fetch: '',
        flags: (if ($dirty | is-not-empty) { $'DIRTY ($dirty | length)' } else { '' }),
        error: ''
    }
}

# A repository that could not be audited, as a row that says so.
def unaudited [root: string, kind: string, message: string]: nothing -> any {
    {
        root: $root,
        kind: $kind,
        head: '',
        owner: '',
        dirty: 0,
        dirty_sample: [],
        stashes: 0,
        ongoing: [],
        replaces: 0,
        spanish: 0,
        spanish_sample: [],
        branches: [],
        tags: [],
        worktrees: 0,
        remote_only: 0,
        remote_only_sample: [],
        fetch: '',
        flags: '',
        error: (cut $message 240)
    }
}

# Every .git under the roots: a directory is a repository, a file a linked worktree.
def git-dirs [roots: list<string>, depth: int]: nothing -> list<string> {
    let found: list<any> = ($roots | each {|root|
        ^find $root -maxdepth $depth -name node_modules -prune -o -name .venv -prune -o -name .git -print
        | lines
        | where {|l| not ($l | is-empty) }
    })
    $found | flatten | sort
}

def main [--depth: int = 4, --json: path = '/tmp/git-audit.json', ...roots: string]: nothing -> nothing {
    const HOME_PREFIX: string = '/Users/lattenero/'
    let dirs: list<string> = (git-dirs $roots $depth)
    print $"git directories found: ($dirs | length)"
    let rows: list<any> = ($dirs | each {|d|
        print $"auditing ($d | str replace -a $HOME_PREFIX '~')"
        try {
            if (($d | path type) == 'dir') { audit-repo ($d | path dirname) } else { audit-worktree $d }
        } catch {|e| unaudited ($d | path dirname) 'error' $e.msg }
    })
    $rows | to json | save --force $json
    print ($rows
        | insert name {|r| $r.root | str replace -a $HOME_PREFIX '~' }
        | select name kind head owner dirty stashes spanish flags)
    print $"written to ($json)"
}
