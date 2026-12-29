#!/opt/homebrew/bin/nu
# diagnose-spanish.nu — why a translated message still trips the receipt's
# Spanish check: it mirrors translation-receipt.nu's bare() (slash tokens,
# quotes and code removed) and prints the STRONG words and the accented tokens
# that survive. <shas> are prefixes as the receipt prints them.
#
# Usage:
#   nu diagnose-spanish.nu <translated.json> [sha-prefix ...]

const STRONG: string = 'del|las|los|para|pero|muy|sin|sobre|también|hasta|donde|desde|cuando|más|qué|cómo|año|según|así|entonces|porque|aunque|está|esto|todas|cada|una|fue|cual'

def bare [text: string]: nothing -> string {
    $text
    | str replace -a -r '\S*/\S*' ''
    | str replace -a -r '«[^»]*»' ''
    | str replace -a -r '"[^"]*"' ''
    | str replace -a -r "(?<![A-Za-z0-9])'[^']*'(?![A-Za-z0-9])" ''
    | str replace -a -r '`[^`]*`' ''
}

def main [translated: path, ...shas: string]: nothing -> nothing {
    let maps: record = (open --raw $translated | from json)
    let targets: list<string> = (if ($shas | is-empty) { $maps | columns } else { $maps | columns | where {|c| $shas | any {|s| $c | str starts-with $s } } })
    for sha in $targets {
        let text: string = ($maps | get $sha)
        let plain: string = (bare $text)
        let words: list<string> = ($plain | parse -r ('(?<w>\b(' + $STRONG + ')\b)') | get -o w | default [] | uniq)
        let accents: list<string> = ($plain | parse -r '(?<w>[^\s]+[áéíóúñ][^\s]*)' | get -o w | default [] | uniq)
        print (($sha | str substring 0..8) + ': strong [' + ($words | str join ' ') + '] accents [' + ($accents | str join ' ') + ']')
    }
}
