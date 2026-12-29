#!/opt/homebrew/bin/nu
# assemble-translations.nu — build the <translated.json> the receipt reads from
# one English file per distinct source text. <src>/order.json holds the
# representative hash of each distinct text, in first-appearance order; the
# English file for position N is <src>/NN.en.txt. Every candidate whose text
# equals a representative's gets that translation.

def main [candidates: path, src: path, out: path]: nothing -> nothing {
    let cand: record = (open --raw $candidates | from json)
    let order: list<string> = (open --raw ($src | path join 'order.json') | from json | get order)
    let pairs: list<record> = ($order | enumerate | each {|e|
        let n: string = (($e.index + 1) | into string | fill -a r -w 2 -c '0')
        let old: string = ($cand | get $e.item)
        let new: string = (open --raw ($src | path join ($n + '.en.txt')) | str trim -r)
        let targets: list<string> = ($cand | transpose sha msg | where msg == $old | get sha)
        {targets: $targets, msg: $new}
    })
    let translated: record = ($pairs | reduce --fold {} {|p, acc|
        $p.targets | reduce --fold $acc {|t, a| $a | upsert $t $p.msg }
    })
    $translated | to json | save --force $out
    print $"assembled ($translated | columns | length) messages into ($out)"
}
