#!/usr/bin/env nu
# repoint-fp-book-paths.nu — one mechanical rewrite across the brain's book
# corpus: the nushell-fp paths move from the pre-subtree clone location
# (~/Projects/nushell-fp, trashed today) to the dev home the fleet imports
# from (~/Scripts/nushell-fp). Pure: file list in, changed-file rows out;
# the caller reviews the diff, commits and reindexes.

def rewrite [p: path]: nothing -> int {
    let src: string = (open --raw $p)
    let out: string = ($src | str replace --all '~/Projects/nushell-fp' '~/Scripts/nushell-fp')
    if $out != $src {
        $out | save --raw --force $p
        1
    } else {
        0
    }
}

# every file arrives from `rg -l` so a miss is the caller's bug, not ours
def main [...files: path]: nothing -> table<file: path, changed: int> {
    $files | each {|f| {file: $f, changed: (rewrite $f)} } | where changed == 1
}
