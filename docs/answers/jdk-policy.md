# JDK distribution installed through Homebrew casks

**Canonical answer for:** `jdk-policy-literal` in `evals/suites/production-recall.json` (the same facts answer `jdk-casks-paraphrase`).
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the JDK notes in `zcode-bot-kotlin/README.md` and the inline comments of `build.gradle.kts`. Those files stay untouched; this document is the single answer.

## Question

Which JDK distribution is installed through Homebrew casks?

## Answer

**Amazon Corretto**, installed with `brew install --cask corretto@25`. Corretto only: never Homebrew's `openjdk` cask and never Temurin. The cask name carries the major version, so a version move means a new cask name.

## Current versions

- The projects pin **Corretto 25**, which is the current **LTS** line (released September 2025).
- As of 2026-12-05 the latest **stable** JDK is **27**, and Amazon ships Corretto 27 builds. So a newer stable than the pinned 25 exists.
- The owner's policy is to run the latest stable JDK and upgrade the projects when one appears. Moving every project from 25 to 27 is its own unit (toolchains, detekt and CI must move together); this document records the policy and today's pin, not a completed upgrade.

## Details

- `agent-brain/bootstrap.nu` checks for Corretto and, when it is missing, prints `install with: brew install --cask corretto@25`.
- `agent-brain/build.gradle.kts` builds with Corretto 25 and runs on 21+; daemon and toolchain share one JVM.
- The macOS login shell and the Gradle daemon JVM are separate concerns; the cask is what installs the JDK.

## Evidence

- `agent-brain/bootstrap.nu` and `agent-brain/build.gradle.kts`.
- Release status cross-checked on the web, 2026-12-05: Java 25 is the current LTS, Java 27 is the current stable, and Corretto 27 builds are published (endoflife.date/amazon-corretto, Java release history).
