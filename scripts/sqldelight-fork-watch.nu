#!/usr/bin/env nu
# The sqldelight fork's upstream watch (ADR-007 stewardship): compares the
# upstream release train against the fork's base and says whether a rebase is
# due. Read-only. Exit codes: 0 = current, 10 = drift (a sentinel can page),
# 1 = the upstream query failed.
#
# aliases: strict

export type PropsPath = string
export type PropsText = string
export type TagText = string
export type LineText = string
export type Flag = bool

# boundary: the GitHub release answer is untrusted JSON; only tag_name is read.
export type GhRelease = any

const PROPS: PropsPath = "/Users/lattenero/Projects/sqldelight/dialects/postgresql/gradle.properties"

# The release tag without its leading v (2.4.1 and v2.4.1 compare equal).
export def strip-tag [tag: TagText]: nothing -> TagText {
    $tag | str replace --regex '^v' ''
}

# The VERSION_NAME line of a properties text: the fork's base lives there.
export def version-line [propsText: PropsText]: nothing -> LineText {
    $propsText | lines | where {|l| $l | str starts-with 'VERSION_NAME=' } | first
}

# The fork's base version: VERSION_NAME=2.4.1-brain2 -> 2.4.1.
export def version-base [line: LineText]: nothing -> TagText {
    $line | split row '=' | get 1 | split row '-' | first
}

# Drift: the upstream release moved past the fork's base.
export def drift? [latest: TagText, base: TagText]: nothing -> Flag {
    $latest != $base
}

# The latest upstream release tag, without the leading v.
def upstream-tag []: nothing -> TagText {
    let release: GhRelease = (http get --headers { Accept: "application/vnd.github+json" } "https://api.github.com/repos/sqldelight/sqldelight/releases/latest")
    strip-tag $release.tag_name
}

# The fork's base version, read from the module's properties file.
def fork-base [props: PropsPath]: nothing -> TagText {
    version-base (version-line (open $props))
}

def prose [latest: TagText, base: TagText, drift: Flag]: nothing -> nothing {
    print $"upstream latest: ($latest) | fork base: ($base)"
    if $drift {
        print $"DRIFT: upstream ($latest) moved past our base ($base) — rebase damian on the release, run the dialect fixtures, bump brainN, re-vendor (ADR-007)"
    } else {
        print "CURRENT: the fork base IS the latest upstream release"
    }
}

def main [
    --props: PropsPath = $PROPS # the module properties carrying VERSION_NAME
    --json  # machine output instead of prose
] : nothing -> nothing {
    let latest: TagText = (try { upstream-tag } catch {|e|
        print -e $"upstream query failed: ($e.msg)"
        exit 1
    })
    let base: TagText = (fork-base $props)
    let drift: Flag = (drift? $latest $base)
    if $json {
        { upstream: $latest, fork_base: $base, drift: $drift } | to json --raw | print
    } else {
        prose $latest $base $drift
    }
    if $drift { exit 10 }
}
