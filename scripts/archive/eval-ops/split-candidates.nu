#!/opt/homebrew/bin/nu
# split-candidates.nu — split a candidates file (git-export-messages.nu output)
# into parts of about <target-chars> characters each, oldest first, so that a
# translation never has to be written as one giant file. Writes
# <out-dir>/<prefix>-part1.json, -part2.json, … and prints their sizes.
#
# Usage:
#   nu split-candidates.nu <candidates.json> <out-dir> <prefix> <target-chars>

def main [candidates: path, out: path, prefix: string, target: int]: nothing -> nothing {
    const START: int = 1
    let all: any = (open --raw $candidates | from json)
    # Walk the messages in order; a new part opens once the current one is full.
    let walk: record = ($all | transpose sha msg | reduce --fold {sum: 0, part: 0, out: []} {|r, acc|
        let part: int = (if ($acc.sum >= $target) or ($acc.part == 0) { $acc.part + 1 } else { $acc.part })
        {sum: (if $part == $acc.part { $acc.sum + ($r.msg | str length) } else { $r.msg | str length }), part: $part, out: ($acc.out | append {sha: $r.sha, msg: $r.msg, part: $part})}
    })
    mkdir $out
    $START..($walk.part) | each {|p|
        let piece: record = ($walk.out | where part == $p | reduce --fold {} {|r, acc| $acc | insert $r.sha $r.msg })
        let file: string = ($out | path expand | into string | path join ($prefix + '-part' + ($p | into string) + '.json'))
        $piece | to json | save --force $file
        print $"($file | path basename): ($piece | columns | length) messages, (($piece | values | each {|m| $m | str length } | math sum) | into string) chars"
    }
}
