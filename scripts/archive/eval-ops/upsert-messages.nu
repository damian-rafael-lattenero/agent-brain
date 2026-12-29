#!/opt/homebrew/bin/nu
# upsert-messages.nu — replace the message of named hashes inside a translated
# json: every <dir>/<sha>.txt (or <sha prefix>.txt) names the full hash it
# rewrites and carries the corrected text. A sha that is not in the file is an
# error; a file that names an ambiguous prefix is an error too.
#
# Usage:
#   nu upsert-messages.nu <translated.json> <dir>

def main [translated: path, dir: path]: nothing -> nothing {
    let maps: record = (open --raw $translated | from json)
    let files: list<string> = (glob ($dir | path join '*.txt') | sort)
    if ($files | is-empty) { error make {msg: 'no *.txt under the upsert dir'} }
    let fixed: record = ($files | reduce --fold $maps {|f, acc|
        let stem: string = ($f | path basename | str replace -a '.txt' '')
        let hits: list<string> = ($acc | columns | where {|c| $c | str starts-with $stem })
        if ($hits | length) != 1 { error make {msg: ($stem + ' matches ' + ($hits | length | into string) + ' hashes')} }
        let text: string = (open --raw $f | str trim -r)
        print $"   ($hits | first | str substring 0..8): replaced ($text | str length) chars"
        $acc | upsert ($hits | first) $text
    })
    $fixed | to json | save --force $translated
    print $"upserted ($files | length) messages into ($translated | path basename)"
}
