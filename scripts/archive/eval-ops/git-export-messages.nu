#!/opt/homebrew/bin/nu
# git-export-messages.nu — the commit messages of a branch that still read as
# Spanish, oldest first, in the shape git-rewrite-messages.nu takes: a JSON
# object { "<hash>": "<message>" }. A message is a candidate when, with its
# quoted spans and code removed, it carries an accented letter or a Spanish
# function word that English does not use; an English message that only quotes
# the owner's Spanish words is not one. The file lists candidates, not
# verdicts: whoever translates reads each one and leaves the English ones out.
#
# Usage:
#   nu git-export-messages.nu <repo> <branch> --out /tmp/bot-messages.json

# Spanish function words English does not use as words.
const STRONG: string = 'del|las|los|para|pero|muy|sin|sobre|también|hasta|donde|desde|cuando|más|qué|cómo|año|según|así|entonces|porque|aunque|está|esto|todas|cada|una|fue|cual'

def git-ok [root: string, args: list<string>]: nothing -> string {
    do { ^git -C $root ...$args } | complete | get stdout | ansi strip | str trim
}

# The message with its quoted spans and code removed.
def bare [text: string]: nothing -> string {
    $text | str replace -a -r '«[^»]*»' '' | str replace -a -r '"[^"]*"' '' | str replace -a -r "'[^']*'" '' | str replace -a -r '`[^`]*`' ''
}

def spanish? [text: string]: nothing -> bool {
    let plain: string = (bare $text)
    let hits: int = ($plain | parse -r ('(?<w>\b(' + $STRONG + ')\b)') | get -o w | default [] | uniq | length)
    ($hits >= 1) or ($plain =~ '[áéíóúñ]')
}

def main [repo: path, branch: string, --out: path = '/tmp/commit-messages.json']: nothing -> nothing {
    let root: string = ($repo | path expand | into string)
    let hashes: list<string> = (git-ok $root [log --reverse --topo-order '--format=%H' $branch] | lines)
    let candidates: list<any> = ($hashes | each {|h|
        let message: string = (git-ok $root [log -1 '--format=%B' $h])
        {hash: $h, message: $message, spanish: (spanish? $message)}
    } | where {|c| $c.spanish })
    let map: record = ($candidates | reduce --fold {} {|c, acc| $acc | insert $c.hash $c.message })
    $map | to json | save --force $out
    print $"($repo | path basename): ($hashes | length) commits, ($candidates | length) candidates; written to ($out)"
    $candidates | each {|c| print ('   ' + ($c.hash | str substring 0..7) + '  ' + (($c.message | str replace -a -r '\s+' ' ') | str substring 0..96)) }
}
