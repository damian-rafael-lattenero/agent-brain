#!/opt/homebrew/bin/nu
# strip-stray-apostrophes.nu — the receipt pairs single quotes left to right,
# so one English apostrophe before a verbatim Spanish quote steals its opening
# quote and the original span reads as lost. This removes every apostrophe that
# lives OUTSIDE the quotes, by rewriting the possessive phrases the translations
# use. It then proves the property: with quotes, double quotes and backticks
# stripped, no apostrophe may remain.
#
# Usage:
#   nu strip-stray-apostrophes.nu <src-dir>

# A file with its quoted spans, double-quoted spans and code spans removed.
def unquoted [text: string]: nothing -> string {
    $text
    | str replace -a -r "'[^']*'" ''
    | str replace -a -r '"[^"]*"' ''
    | str replace -a -r '`[^`]*`' ''
}

def main [src: path]: nothing -> nothing {
    let apos: string = "\u{27}"
    let edits: list<record> = [
        {find: ('Two of Damian' + $apos + 's requests') put: 'Two requests from Damian'}
        {find: ('Damian' + $apos + 's') put: 'Damian'}
        {find: ('the diff' + $apos + 's REAL green') put: 'the REAL green of the diff'}
        {find: ('wrote the line' + $apos + 's tokens') put: 'wrote the tokens of the line'}
        {find: ('the shadow' + $apos + 's MutationObserver') put: 'the MutationObserver of the shadow'}
        {find: ('insertDelRuns' + $apos + ' idempotency signature') put: 'the idempotency signature of insertDelRuns'}
        {find: ('the plugin' + $apos + 's complete map') put: 'the complete map of the plugin'}
        {find: ('pierre' + $apos + 's shadow') put: 'the shadow of pierre'}
        {find: ('pierre' + $apos + 's syntax tokens') put: 'the syntax tokens of pierre'}
        {find: ('the session' + $apos + 's default') put: 'the default'}
        {find: ('the same repo' + $apos + 's tree') put: 'the tree of the same repo'}
        {find: ('THIS task' + $apos + 's turns') put: 'the turns of THIS task'}
        {find: ('from every tools/call' + $apos + 's') put: 'from'}
        {find: ('when it is this session' + $apos + 's)') put: 'when it belongs to this session)'}
        {find: ('every task' + $apos + 's history') put: 'the history of every task'}
        {find: ('another session' + $apos + 's prompt') put: 'a prompt from another session'}
        {find: ('this session' + $apos + 's open turn') put: 'the open turn of this session'}
        {find: ('the previous view' + $apos + 's DOM') put: 'the DOM of the previous view'}
        {find: ('the row' + $apos + 's end') put: 'the end of the row'}
        {find: ('the gesture' + $apos + 's stable') put: 'the stable'}
        {find: ('the word' + $apos + 's edge') put: 'the edge of the word'}
        {find: ('no man' + $apos + 's land') put: 'a dead zone'}
        {find: ('shiki' + $apos + 's `nu` grammar') put: 'the `nu` grammar of shiki'}
        {find: ('the rail' + $apos + 's ＋/↩ hover') put: 'the ＋/↩ hover of the rail'}
        {find: ('the second needle' + $apos + 's locate') put: 'the locate of the second needle'}
        {find: ('0.9.12' + $apos + 's 50%') put: 'the 50% of 0.9.12'}
    ]
    let files: list<string> = (glob ($src | path join '*.en.txt') | sort)
    for f in $files {
        let text: string = (open --raw $f)
        let after: string = ($edits | reduce --fold $text {|e, acc| $acc | str replace -a $e.find $e.put })
        if $after != $text { $after | save --force $f }
    }
    let stray: list<string> = ($files | each {|f|
        let left: string = (unquoted (open --raw $f))
        if ($left | str contains $apos) {
            let bad: string = ($left | lines | where {|l| $l | str contains $apos} | first | default '')
            [((($f | path basename) + ' :: ' + ($bad | str substring 0..90)))]
        } else { [] }
    } | flatten)
    if ($stray | is-empty) {
        print $"PASS - ($files | length) files, no apostrophe lives outside a quoted span"
    } else {
        print $"FAIL - ($stray | length) files still carry a stray apostrophe:"
        $stray | each {|s| print ('   ' + $s) }
        exit 1
    }
}
