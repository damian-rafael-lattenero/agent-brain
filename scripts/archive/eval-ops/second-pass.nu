#!/opt/homebrew/bin/nu
# second-pass.nu — minimal rewording of messages that are already English except
# for a Spanish word or two. Each edit names the commit by prefix, the exact
# fragment and its replacement, and how many times the fragment must occur —
# the script writes nothing when a count is off, so an edit can never land in
# the wrong message or twice.
#
# Usage:
#   nu second-pass.nu <repo> <edits.json> <out-dir>
#   edits.json: [{"sha": "<prefix>", "find": "...", "put": "...", "times": 1}]

def main [repo: path, edits: path, out: path]: nothing -> nothing {
    let table: list<record> = (open --raw $edits | from json)
    let raw: string = (^git -C $repo log --format='%x01%H%x02%B' master | str join '')
    let commits: list<record> = ($raw | split row "\u{1}" | where {|c| not ($c | str trim | is-empty) } | each {|c|
        let parts: list<string> = ($c | split row "\u{2}")
        {sha: ($parts | first | str trim), msg: ($parts | skip 1 | str join "\u{2}")}
    })
    let selected: list<string> = ($table | get sha | uniq)
    let wanted: list<record> = ($selected | each {|pre|
        let hits: list<record> = ($commits | where {|c| $c.sha | str starts-with $pre })
        if ($hits | length) != 1 { error make {msg: ($pre + ' matches ' + ($hits | length | into string) + ' commits')} }
        $hits | first
    })
    let rewritten: list<record> = ($wanted | each {|c|
        let mine: list<record> = ($table | where sha == ($c.sha | str substring 0..($c.sha | str length)))
        let text: string = ($table | where {|e| $c.sha | str starts-with $e.sha } | reduce --fold $c.msg {|e, acc|
            let found: int = (($acc | split row $e.find | length) - 1)
            if $found != $e.times { error make {msg: (($c.sha | str substring 0..8) + ': ' + $e.find + ' occurs ' + ($found | into string) + ' times, expected ' + ($e.times | into string))} }
            $acc | str replace -a $e.find $e.put
        })
        {sha: $c.sha, old: $c.msg, msg: $text}
    })
    mkdir $out
    let candidates: record = ($rewritten | reduce --fold {} {|r, acc| $acc | upsert $r.sha $r.old })
    let translated: record = ($rewritten | reduce --fold {} {|r, acc| $acc | upsert $r.sha $r.msg })
    $candidates | to json | save --force ($out | path join 'candidates.json')
    $translated | to json | save --force ($out | path join 'translated.json')
    $rewritten | each {|r|
        print ('== ' + ($r.sha | str substring 0..8))
        let before: list<string> = ($r.old | lines | where {|l| not ($r.msg | lines | any {|m| $m == $l }) })
        let after: list<string> = ($r.msg | lines | where {|l| not ($r.old | lines | any {|m| $m == $l }) })
        $before | each {|l| print ('   - ' + ($l | str trim | str substring 0..150)) }
        $after | each {|l| print ('   + ' + ($l | str trim | str substring 0..150)) }
    }
    print $"candidates and translations written under ($out | path expand)"
}
