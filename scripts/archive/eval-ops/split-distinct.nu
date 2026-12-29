#!/opt/homebrew/bin/nu
# split-distinct.nu — one file per DISTINCT source text, in first-appearance
# order, plus order.json (the representative hash of each). Duplicated messages
# are translated once; assemble-translations.nu expands them back to every hash.
#
# Usage:
#   nu split-distinct.nu <candidates.json> <src-dir>

def main [candidates: path, src: path]: nothing -> nothing {
    let cand: record = (open --raw $candidates | from json)
    let rows: list<record> = ($cand | transpose sha msg)
    let seen: record = ($rows | reduce --fold {texts: [], firsts: []} {|r, acc|
        if ($r.msg in $acc.texts) { $acc } else { {texts: ($acc.texts | append $r.msg), firsts: ($acc.firsts | append $r.sha)} }
    })
    mkdir $src
    $seen.texts | enumerate | each {|e|
        let n: string = (($e.index + 1) | into string | fill -a r -w 2 -c '0')
        $e.item | save --force ($src | path join ($n + '.txt'))
    }
    {order: $seen.firsts} | to json | save --force ($src | path join 'order.json')
    print $"($seen.texts | length) distinct texts of ($rows | length) messages → ($src | path expand)"
    $seen.firsts | enumerate | each {|e|
        let n: string = (($e.index + 1) | into string | fill -a r -w 2 -c '0')
        let dupes: int = (($rows | where msg == ($seen.texts | get $e.index) | length) - 1)
        print $"   ($n): ($e.item | str substring 0..8) with ($dupes) same-text repeats"
    }
}
