#!/opt/homebrew/bin/nu
# scan-residual.nu — the residual-Spanish pass: every commit whose message still
# carries a Spanish word or an accent OUTSIDE its quotes. Prints the short sha,
# the subject and the offending lines, so each hit can be judged (a real Spanish
# word to translate, a quoted request, or an English look-alike such as TodoWrite).
#
# Usage:
#   nu scan-residual.nu <repo> [extra-word ...]

const WORDS: string = 'queda|sigue|hace|entre|siempre|nunca|después|ahora|mismo|otra|otro|todo|toda|todos|hay|están|hacer|puede|debe|sólo|porque|los|las|del|una|para|pero|sin|sobre|también|hasta|donde|desde|cuando|más|qué|cómo|año|según|así|entonces|aunque|está|esto|todas|cada|fue|cual|fase|arregla|añade|quedó|cerró|tenés|decís|fíjate|búsqueda|medición|común|número|descarté|tildó|extensión|diálogo'

def bare [m: string]: nothing -> string {
    $m
    | str replace -a -r '«[^»]*»' ''
    | str replace -a -r '«[^»]*»' ''
    | str replace -a -r '"[^"]*"' ''
    | str replace -a -r "(?<![A-Za-z0-9])'[^']*'(?![A-Za-z0-9])" ''
    | str replace -a -r '`[^`]*`' ''
    | str replace -a -r '\S*/\S*' ''
}

def main [repo: path, ...extra: string]: nothing -> nothing {
    let words: string = (if ($extra | is-empty) { $WORDS } else { ($WORDS + '|' + ($extra | str join '|')) })
    let raw: string = (^git -C $repo log --format='%x01%H%x02%B' master | str join '')
    let commits: list<record> = ($raw | split row "\u{1}" | where {|c| not ($c | str trim | is-empty) } | each {|c|
        let parts: list<string> = ($c | split row "\u{2}")
        {sha: ($parts | first | str trim), msg: ($parts | skip 1 | str join "\u{2}")}
    })
    let flagged: list<record> = ($commits | each {|c|
        let stripped: string = (bare $c.msg)
        let hits: list<string> = ($stripped | parse -r ('(?<w>\b(' + $words + ')\b)') | get -o w | default [] | uniq)
        let accents: list<string> = ($stripped | parse -r '(?<w>[^\s]+[áéíóúñ][^\s]*)' | get -o w | default [] | uniq)
        if (($hits | is-empty) and ($accents | is-empty)) { [] } else {
            let lines: list<string> = ($c.msg | lines | where {|l|
                let s: string = (bare $l)
                (($s | parse -r ('(?<w>\b(' + $words + ')\b)') | get -o w | default [] | length) > 0) or (($s | parse -r '(?<w>[^\s]+[áéíóúñ][^\s]*)' | get -o w | default [] | length) > 0)
            } | first 3)
            [{sha: ($c.sha | str substring 0..8), words: (($hits | str join ' ') + ' [' + ($accents | str join ' ') + ']'), subject: ($c.msg | lines | first | str substring 0..70), lines: $lines}]
        }
    } | flatten)
    print (($repo | path basename) + ': ' + ($flagged | length | into string) + ' of ' + ($commits | length | into string) + ' commits still carry Spanish')
    $flagged | each {|f|
        print ('== ' + $f.sha + ' [' + (($f | get words | str join ' ')) + ']  ' + $f.subject)
        $f.lines | each {|l| print ('     ' + ($l | str trim | str substring 0..170)) }
    }
}
