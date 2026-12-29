#!/opt/homebrew/bin/nu
# audit-translation.nu — how English a translated.json really is, per message:
# the share of English function words and any STRONG Spanish word left outside
# a properly paired quote. A message whose English share is low, or that still
# carries stray Spanish, is flagged with its first line so a human can repair it.
#
# Usage:
#   nu audit-translation.nu <translated.json>

const STRONG: string = 'del|las|los|para|pero|muy|sin|sobre|también|hasta|donde|desde|cuando|más|qué|cómo|año|según|así|entonces|porque|aunque|está|esto|todas|cada|una|fue|cual'
const ENGLISH: string = 'the|of|and|to|is|are|in|that|with|for|on|by|at|from|as|or|not|be|it|this|was|no|but|its|an|which|when|if|then|so|into|only|now|one|per|all|also|after|before|same|more|two|new|does|can|has|have|will|would|should|there|their|them|they|we|you|your|every|each|only|still|just|than|too|very'

def main [translated: path]: nothing -> nothing {
    let maps: record = (open --raw $translated | from json)
    let rows: list<record> = ($maps | transpose sha msg | each {|r|
        let text: string = $r.msg
        let words: int = ($text | str replace -a -r '[^A-Za-záéíóúñ]+' ' ' | str trim | split row ' ' | where {|w| ($w | str length) > 0 } | length)
        let en: int = (($text | str replace -a -r '[^A-Za-z]+' ' ' | parse -r ('(?<w>\b(' + $ENGLISH + ')\b)') | get -o w | default [] | length))
        let stray: list<string> = ($text | parse -r ('(?<w>\b(' + $STRONG + ')\b)') | get -o w | default [] | uniq)
        let accents: list<string> = ($text | parse -r '(?<w>[^\s]+[áéíóúñ][^\s]*)' | get -o w | default [] | uniq)
        let ratio: float = (if $words == 0 { 1.0 } else { $en / $words })
        {sha: ($r.sha | str substring 0..8), words: $words, english: $ratio, spanish: (($stray | str join ' ') + ' ' + ($accents | str join ' ') | str trim), subject: ($text | lines | first | str substring 0..70)}
    })
    let bad: list<record> = ($rows | where {|r| ($r.english < 0.45) or (not ($r.spanish | is-empty)) })
    print $"messages: ($rows | length) · flagged: ($bad | length)"
    $bad | each {|r|
        print ('   ' + $r.sha + ' en=' + ($r.english | math round --precision 2 | into string) + ' words=' + ($r.words | into string) + ' spanish=[' + $r.spanish + '] :: ' + $r.subject)
    }
}
