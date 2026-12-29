# CI/CD census — every git repo in ~/Projects: remote, workflows, last Actions verdict.
def main []: nothing -> nothing {
    let rows: list<record> = (ls ~/Projects
        | where type == dir
        | get name
        | each {|d|
            let gitDir: bool = (($d | path join ".git") | path exists)
            if not $gitDir { return null }
            let wfDir: string = ($d | path join ".github/workflows")
            let wf: list<string> = (if ($wfDir | path exists) {
                ls $wfDir | get name | path basename
            } else { [] })
            let remote: string = (do -i { git -C $d remote get-url origin } | complete | get stdout | str trim)
            let branch: string = (do -i { git -C $d branch --show-current } | complete | get stdout | str trim)
            {
                repo: ($d | path basename)
                remote: ($remote | default "(no remote)")
                branch: $branch
                workflows: ($wf | str join ", ")
            }
        }
        | compact)
    print ($rows | table -w 120)
}
