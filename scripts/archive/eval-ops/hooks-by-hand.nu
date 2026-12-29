#!/opt/homebrew/bin/nu
# hooks-by-hand.nu — the post-merge control for work done where hooks do not
# fire (subagent sessions): every .nu file under <dir> is fed to the file
# hooks as a Write payload, exactly as the harness would, and each verdict is
# counted. Run it on the branch and on master: a verdict the branch adds is a
# regression; one both share is older than the branch.
#
# Usage:
#   nu hooks-by-hand.nu <dir>

# Every Nushell file under a directory.
def files-of [dir: string]: nothing -> list<string> {
    ^find $dir -name '*.nu' -type f | lines | where {|l| not ($l | is-empty) } | sort
}

# One hook's verdict on one file, as the harness would have received it.
def verdict [hook: string, path: string]: nothing -> record {
    let payload: string = ({tool_name: 'Write', tool_input: {file_path: $path, content: (open --raw $path)}} | to json)
    let r: record = (do { $payload | nu --stdin $hook } | complete)
    let said: string = (($r.stdout + $r.stderr) | ansi strip | lines | where {|l| not ($l | str trim | is-empty) } | first | default '')
    {hook: ($hook | path basename), file: $path, exit: $r.exit_code, said: $said}
}

def main [dir: path]: nothing -> nothing {
    const HOOKS: string = '/Users/lattenero/.zcode/hooks'
    const NAMES: list<string> = ['nushell-typing.nu' 'anti-pattern-lint.nu' 'english-law.nu']
    let root: string = ($dir | path expand | into string)
    let files: list<string> = (files-of $root)
    let rows: list<any> = ($NAMES | each {|n| $files | each {|f| verdict ($HOOKS | path join $n) $f } } | flatten)
    print $"== ($root | path basename): ($files | length) Nushell files, ($NAMES | length) hooks"
    $NAMES | each {|n|
        let mine: list<any> = ($rows | where hook == $n)
        let denied: list<any> = ($mine | where exit == 2)
        let spoke: list<any> = ($mine | where {|r| ($r.exit == 0) and (not ($r.said | is-empty)) })
        print $"   ($n): denied ($denied | length) · advisory ($spoke | length)"
        $denied | first 10 | each {|r| print ('      DENY ' + ($r.file | str replace -a $root '') + ' — ' + ($r.said | str replace -a -r '\s+' ' ' | str substring 0..120)) }
    }
    $rows | to json | save --force ('/tmp/hooks-by-hand-' + ($root | path basename) + '.json')
}
