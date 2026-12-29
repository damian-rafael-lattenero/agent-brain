#!/usr/bin/env nu

# Proves the Nushell side of the id law, live:
#   1. an alias chain (Id -> ChunkId/DocId) compiles but provides NO nominal
#      distinction: a ChunkId is accepted where a DocId is expected;
#   2. a tagged record (record<chunk: int> vs record<doc: int>) IS structurally
#      distinct, so the parser rejects the wrong id at the call site.
# Read-only; every step logs what it is doing.

type Completed = record<exit_code: int, stdout: string, stderr: string>

const ALIAS_CHAIN: string = 'type Id = int; type ChunkId = Id; type DocId = Id; let c: ChunkId = 1; let d: DocId = $c; $d'
const TAGGED_OK: string = 'type Chunk = record<chunk: int>; do {|id: Chunk| $id.chunk} {chunk: 1}'
const TAGGED_WRONG: string = 'type Chunk = record<chunk: int>; type Doc = record<doc: int>; do {|id: Chunk| $id.chunk} {doc: 1}'

def exitOf [code: string]: nothing -> int {
    let run: record<exit_code: int, stdout: string, stderr: string> = (do { ^nu -c $code } | complete)
    $run.exit_code
}

def main []: nothing -> nothing {
    print "[1/4] alias chain: a ChunkId flows into a DocId parameter"
    let aliasExit: int = (exitOf $ALIAS_CHAIN)
    print $"      exit=($aliasExit), 0 means the compiler accepted the mix"

    print "[2/4] tagged record: the correct tag is accepted"
    let okExit: int = (exitOf $TAGGED_OK)
    print $"      exit=($okExit)"

    print "[3/4] tagged record: the wrong tag is rejected"
    let wrongExit: int = (exitOf $TAGGED_WRONG)
    print $"      exit=($wrongExit), non-zero means the parser refused"

    print "[4/4] verdict"
    let checks: list<bool> = [
        ($aliasExit == 0)
        ($okExit == 0)
        ($wrongExit != 0)
    ]
    let ok: bool = ($checks | all {|check| $check })
    print $"      checks=($checks | to json) ok=($ok)"
    if not $ok {
        error make {msg: "the Nu id law did not hold as expected"}
    }
}
