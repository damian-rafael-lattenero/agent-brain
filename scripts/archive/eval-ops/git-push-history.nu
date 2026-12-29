#!/opt/homebrew/bin/nu
# git-push-history.nu — what GitHub actually received. Every push, branch
# creation and deletion of the last days, per repository, read from the
# GitHub events API: a push that moved its branch forward leaves the old tip
# an ancestor of the new one; one that did not rewrote the branch, and is
# then held to the same proof as a diverged branch — are the old tip's
# commits still inside the new history? Read-only.
#
# Usage:
#   nu git-push-history.nu /tmp/git-audit.json --days 3 --json /tmp/git-push-history.json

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

# Whether a commit is in the local repository.
def exists [root: string, sha: string]: nothing -> bool {
    if ($sha | is-empty) { false } else { (git $root [cat-file -e ($sha + '^{commit}')]).exit_code == 0 }
}

# Whether [old] is an ancestor of [new].
def ancestor [root: string, old: string, new: string]: nothing -> bool {
    (git $root [merge-base --is-ancestor $old $new]).exit_code == 0
}

# How many of a history's commit subjects still read as Spanish.
def spanish-in [root: string, sha: string]: nothing -> int {
    rows (git-ok $root [log '--format=%H%x09%s' $sha]) | where {|s| $s =~ $SPANISH } | length
}

# The pushes, creations and deletions GitHub recorded for a repository.
def events [owner: string, repo: string]: nothing -> list<any> {
    let r: record = (do { ^gh api $'repos/($owner)/($repo)/events?per_page=100' } | complete)
    if $r.exit_code == 0 {
        # gh paints its JSON with ANSI colors even through a pipe.
        $r.stdout | ansi strip | from json
        | where {|e| $e.type in ['PushEvent' 'CreateEvent' 'DeleteEvent'] }
        | each {|e|
            {
                at: $e.created_at,
                who: $e.actor.login,
                kind: $e.type,
                ref: ($e.payload | get -o ref | default ''),
                ref_type: ($e.payload | get -o ref_type | default ''),
                before: ($e.payload | get -o before | default ''),
                head: ($e.payload | get -o head | default '')
            }
        }
    } else {
        [{at: '', who: '', kind: 'GH ERROR', ref: (cut ($r.stderr | str trim) 160), ref_type: '', before: '', head: ''}]
    }
}

# One GitHub event, judged against the local repository.
def judge [root: string, repo: string, e: any]: nothing -> any {
    let before: string = ($e | get -o before | default '')
    let head: string = ($e | get -o head | default '')
    let fresh: bool = (($before | str replace -a '0' '') | is-empty)
    let pushed: string = (if (exists $root $before) { git-ok $root [rev-list --count ($before + '..' + $head)] } else { '0' })
    let verdict: string = (pick [
        ($e.kind == 'CreateEvent')
        ($e.kind == 'DeleteEvent')
        ($e.kind == 'GH ERROR')
        $fresh
        (not (exists $root $before))
    ] [
        'created'
        'DELETED'
        ($e.ref)
        'branch created'
        'old tip not in the local repository'
    ] (if (ancestor $root $before $head) {
        $"forward push, +($pushed) commits"
    } else {
        history-check $root $head $before
    }))
    let rewrote: bool = ($verdict =~ 'rewritten|UNSAFE|diverged')
    {
        repo: $repo,
        at: ($e.at | str substring 0..15),
        who: $e.who,
        ref: ($e.ref | str replace -a 'refs/heads/' '' | str replace -a 'refs/tags/' 'tag:'),
        kind: $e.kind,
        verdict: $verdict,
        es_before: (if $rewrote { spanish-in $root $before } else { -1 }),
        es_after: (if $rewrote { spanish-in $root $head } else { -1 }),
        before: ($before | str substring 0..7),
        head: ($head | str substring 0..7)
    }
}

def main [audit: path, --days: int = 3, --json: path = '/tmp/git-push-history.json']: nothing -> nothing {
    const OWNER: string = 'damian-rafael-lattenero'
    let repos: list<any> = (open --raw $audit | from json | where {|r| $r.kind == 'repo' and $r.owner == $OWNER })
    let cutoff: datetime = ((date now) - (($days | into string) + 'day' | into duration))
    let rows: list<any> = ($repos | each {|r|
        let name: string = (git-ok $r.root [remote get-url origin] | path basename | str replace -a '.git' '')
        print $"reading events: ($name)"
        events $OWNER $name
        | where {|e| ($e.kind == 'GH ERROR') or (($e.at | into datetime) > $cutoff) }
        | each {|e| judge $r.root $name $e }
    } | flatten)
    $rows | to json | save --force $json
    print ($rows | select repo at who ref verdict es_before es_after before head | to tsv | to text --no-newline)
    print $"events in the last ($days) day window: ($rows | length) — written to ($json)"
}
