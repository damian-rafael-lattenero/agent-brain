#!/opt/homebrew/bin/nu
# merge-parts.nu — fold several translated.json parts (one per candidates part)
# into the single record rewrite-and-push.nu reads. A hash repeated across parts
# is an error: split-candidates.nu partitions, so parts never overlap.
#
# Usage:
#   nu merge-parts.nu <out.json> <part.json> ...

def main [out: path, ...parts: path]: nothing -> nothing {
    let merged: record = ($parts | reduce --fold {} {|p, acc|
        let part: record = (open --raw $p | from json)
        let dup: list<string> = ($part | columns | where {|c| $c in ($acc | columns) })
        if ($dup | is-not-empty) { error make {msg: (($p | into string) + ' repeats hashes: ' + ($dup | first 2 | str join ' '))} }
        let next: record = ($part | transpose sha msg | reduce --fold $acc {|r, a| $a | upsert $r.sha $r.msg })
        print $"   ($p | path basename): +($part | columns | length) → ($next | columns | length) messages"
        $next
    })
    $merged | to json | save --force $out
    print $"merged ($parts | length) parts → ($merged | columns | length) messages in ($out)"
}
