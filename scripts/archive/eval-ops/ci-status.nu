# CI status — last runs per repo with workflows, via gh (ansi strip: gh paints even piped).
def main []: nothing -> nothing {
    let repos: list<string> = [
        agent-brain
        bot
        haskell-rules-and-mcp
        kap
        sqldelight
        whatsdigest-kt
        zcode-bot-kotlin
    ]
    let rows: list<record> = ($repos
        | each {|r|
            let runs: list<any> = (do -i {
                gh run list -R $"damian-rafael-lattenero/($r)" --limit 8 --json workflowName,status,conclusion,headBranch,createdAt
            } | complete | get stdout | ansi strip | from json | default [])
            {
                repo: $r
                latest: ($runs | select workflowName conclusion headBranch createdAt | table -w 105)
            }
        })
    for r in $rows {
        print $"=== ($r.repo) ==="
        print $r.latest
        print ''
    }
}
