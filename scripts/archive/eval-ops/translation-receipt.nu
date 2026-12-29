#!/opt/homebrew/bin/nu
# translation-receipt.nu — the mechanical receipt of translated commit
# messages. For every hash in <translated.json> the original is looked up in
# <candidates.json> (git-export-messages.nu wrote it) and the pair must keep,
# on both sides, exactly the same: code spans, angle-quoted and double-quoted
# strings, numbers, hex hashes, urls and dotted tokens (paths, versions). A
# single-quoted string only has to survive: English apostrophes ("daemon's")
# would otherwise read as new quotes. The translation must read English once
# its quotes, code and slash-joined identifiers are removed, and its length
# must sit between half and double the original's. A translated hash that is
# not a candidate is a finding. Exit 1 on any finding.
#
# Usage:
#   nu translation-receipt.nu <candidates.json> <translated.json>

# Spanish function words English does not use as words.
const STRONG: string = 'del|las|los|para|pero|muy|sin|sobre|también|hasta|donde|desde|cuando|más|qué|cómo|año|según|así|entonces|porque|aunque|está|esto|todas|cada|una|fue|cual'

# One rule of the receipt: what it checks, how it extracts, and whether a
# span that appears only in the translation is a finding too.
type Rule = record<name: string, pattern: string, both: bool>

# The spans of [text] a pattern names x, sorted so order never matters.
def spans-of [text: string, pattern: string]: nothing -> list<string> {
    $text | parse -r $pattern | get -o x | default [] | sort
}

# The text with its slash-joined identifiers, quoted spans and code removed.
# A single quote only opens or closes a quoted span when it does not sit inside
# a word: English apostrophes (task's, session's) would otherwise pair with the
# real quotes and hide Spanish from the check.
def bare [text: string]: nothing -> string {
    $text
    | str replace -a -r '«[^»]*»' ''
    | str replace -a -r '"[^"]*"' ''
    | str replace -a -r "(?<![A-Za-z0-9])'[^']*'(?![A-Za-z0-9])" ''
    | str replace -a -r '`[^`]*`' ''
    | str replace -a -r '\S*/\S*' ''
}

def spanish? [text: string]: nothing -> bool {
    let plain: string = (bare $text)
    let hits: int = ($plain | parse -r ('(?<w>\b(' + $STRONG + ')\b)') | get -o w | default [] | uniq | length)
    ($hits >= 1) or ($plain =~ '[áéíóúñ]')
}

def main [candidates: path, translated: path]: nothing -> nothing {
    const RULES: list<Rule> = [
        {name: 'code spans', pattern: '`(?<x>[^`]*)`', both: true}
        {name: 'angle-quoted strings', pattern: '«(?<x>[^»]*)»', both: true}
        {name: 'double-quoted strings', pattern: '"(?<x>[^"]*)"', both: true}
        {name: 'single-quoted strings', pattern: "(?<![A-Za-z0-9])'(?<x>[^'\n]*)'(?![A-Za-z0-9])", both: false}
        {name: 'urls', pattern: '(?<x>https?://[^[:space:])]]+)', both: true}
        {name: 'hex hashes', pattern: '\b(?<x>[0-9a-f]{7,40})\b', both: true}
        {name: 'numbers', pattern: '(?<x>[0-9][0-9.]*[0-9]|[0-9])', both: true}
        {name: 'dotted tokens', pattern: '(?<x>[A-Za-z0-9_./-]+\.[A-Za-z0-9]+)', both: true}
    ]
    let origin: any = (open --raw $candidates | from json)
    let maps: any = (open --raw $translated | from json)
    let findings: list<string> = ($maps | transpose sha new | each {|r|
        let old: string = ($origin | get -o $r.sha | default '')
        if ($old | is-empty) {
            [(($r.sha | str substring 0..7) + ' — not a candidate of this repository')]
        } else {
            let ruleFindings: list<string> = ($RULES | each {|rule|
                let before: list<string> = (spans-of $old $rule.pattern)
                let after: list<string> = (spans-of $r.new $rule.pattern)
                let lost: list<string> = ($before | where {|s| $s not-in $after })
                let gained: list<string> = (if $rule.both { $after | where {|s| $s not-in $before } } else { [] })
                if ($lost | is-empty) and ($gained | is-empty) {
                    []
                } else {
                    [(($r.sha | str substring 0..7) + ' — ' + $rule.name + ': lost [' + ($lost | first 3 | str join ' ') + '] gained [' + ($gained | first 3 | str join ' ') + ']')]
                }
            } | flatten)
            let language: list<string> = (if (spanish? $r.new) {
                [(($r.sha | str substring 0..7) + ' — still reads Spanish: ' + ((bare $r.new) | str substring 0..80))]
            } else {
                []
            })
            let ratio: float = (($r.new | str length) / ($old | str length))
            let length: list<string> = (if ($ratio < 0.5) or ($ratio > 2.0) {
                [(($r.sha | str substring 0..7) + ' — length ratio ' + ($ratio | math round --precision 2 | into string))]
            } else {
                []
            })
            ($ruleFindings | append $language | append $length)
        }
    } | flatten)
    let kept: int = ($maps | columns | length)
    print $"($kept) translated messages checked against ($origin | columns | length) candidates"
    if ($findings | is-empty) {
        print 'RECEIPT PASS - every translated message keeps its code, quotes, numbers, hashes, urls and paths, and reads English'
    } else {
        print $"RECEIPT FAIL - ($findings | length) findings:"
        $findings | each {|f| print ('   ' + $f) }
        exit 1
    }
}
