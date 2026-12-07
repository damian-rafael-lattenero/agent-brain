# bootstrap.nu unit — the dependency classifiers: executability, the house
# Corretto rule (Amazon only: Homebrew's openjdk and Temurin are refused), and
# the exit contract that a missing dependency never reads as ready.
# kind: unit
use std/assert
use ../bootstrap.nu [is-exec corretto? exit-code]

type VersionText = string
type LineText = string
type MissingFlag = bool
type ExitCode = int

assert (is-exec "/bin/sh") "an executable on PATH is executable"
assert (not (is-exec "/etc/hosts")) "a readable non-executable file is not executable"
assert (not (is-exec "/definitely/not/here")) "an absent path is not executable"

let corretto: VersionText = 'openjdk version "25.0.1" 2025-10-21 LTS
OpenJDK Runtime Environment Corretto-25.0.1.8.1 (build 25.0.1+8-LTS)'
assert (corretto? $corretto) "the Corretto build is the house JDK"

let homebrew: VersionText = 'openjdk version "25.0.1"
OpenJDK Runtime Environment Homebrew (build 25.0.1)'
assert (not (corretto? $homebrew)) "Homebrew's openjdk is not the house JDK"

let temurin: VersionText = 'openjdk version "25.0.1"
OpenJDK Runtime Environment Temurin-25.0.1+8 (build 25.0.1+8)'
assert (not (corretto? $temurin)) "Temurin is not the house JDK"

let empty: LineText = ""
assert (not (corretto? $empty)) "an unreadable version is not a Corretto"

let missing: ExitCode = (exit-code true)
assert equal $missing 1 "any missing dependency fails the bootstrap"
let complete: ExitCode = (exit-code false)
assert equal $complete 0 "a complete environment exits 0"

# The whole contract in one law: ready is impossible while anything is missing.
let anyMissing: MissingFlag = true
assert (not ((exit-code $anyMissing) == 0)) "a missing dependency may never end in the ready line"

print "bootstrap ok — executable probe, Corretto-only, missing dependency always exits 1"
exit 0
