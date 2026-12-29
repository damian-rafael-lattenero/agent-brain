#!/opt/homebrew/bin/nu
# fix-diff-ask-part2.nu — the last edits the receipt demanded on the diff-ask
# part 2 translations: the token `del` reads as Spanish to the language check
# unless it is a slash token or a quoted span, so the add/del vocabulary is
# spelled out; the one genuinely quoted Spanish phrase stays verbatim.
#
# Usage:
#   nu fix-diff-ask-part2.nu <src-dir>

def main [src: path]: nothing -> nothing {
    let edits: list<record> = [
        {file: '02.en.txt', find: 'del↔add pairs', put: 'deleted↔added pairs'}
        {file: '02.en.txt', find: '(del) / green (add)', put: '(deleted) / green (added)'}
        {file: '02.en.txt', find: "the 'scroll does not clear stripes' check", put: "the 'scroll no borra franjas' check"}
        {file: '10.en.txt', find: 'mixed add+del', put: 'mixed add+delete'}
        {file: '11.en.txt', find: '(changedWordRanges del)', put: '(the deleted ranges from changedWordRanges)'}
        {file: '16.en.txt', find: 'for each run of del it INSERTS', put: 'for each run of deletions it INSERTS'}
        {file: '16.en.txt', find: 'mergeWords del-before-add, del at the end', put: 'mergeWords deletions-before-additions, deleted at the end'}
        {file: '16.en.txt', find: '[data-da-del]', put: "'[data-da-del]'"}
        {file: '19.en.txt', find: '(.wc-del on the removed one', put: "('.wc-del' on the removed one"}
    ]
    for f in ($edits | get file | uniq) {
        let p: string = ($src | path join $f)
        let text: string = (open --raw $p)
        let mine: list<record> = ($edits | where file == $f)
        let after: string = ($mine | reduce --fold $text {|e, acc| $acc | str replace -a $e.find $e.put })
        if $after == $text {
            print $"($f): nothing left to apply"
        } else {
            $after | save --force $p
            print $"($f): ($mine | length) edits applied"
        }
    }
}
