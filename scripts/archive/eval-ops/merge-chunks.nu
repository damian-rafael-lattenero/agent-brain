#!/opt/homebrew/bin/nu
# merge-chunks.nu — fold sha→message chunks into one translated.json, refusing a
# chunk that is not valid JSON or repeats a hash. Prints the count after every
# chunk so a stall shows exactly how far the work got.
#
# Usage:
#   nu merge-chunks.nu <dir-with-chunk-*.json> <out.json>

def main [dir: path, out: path]: nothing -> nothing {
    let files: list<string> = (glob ($dir | path join 'chunk-*.json') | sort)
    if ($files | is-empty) { error make {msg: ('no chunk-*.json files in ' + ($dir | into string))} }
    let merged: record = ($files | reduce --fold {} {|f, acc|
        let part: record = (open --raw $f | from json)
        let dup: list<string> = ($part | columns | where {|c| $c in ($acc | columns) })
        if ($dup | is-not-empty) { error make {msg: ($f + ' repeats hashes already merged: ' + ($dup | first 2 | str join ' '))} }
        let next: record = ($part | transpose sha msg | reduce --fold $acc {|r, a| $a | upsert $r.sha $r.msg })
        print $"   ($f | path basename): +($part | columns | length) → ($next | columns | length) messages"
        $next
    })
    $merged | to json | save --force $out
    print $"merged ($files | length) chunks → ($merged | columns | length) messages in ($out)"
}
