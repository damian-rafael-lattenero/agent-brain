# Held-out 150: audit of the 12 canonical misses

Date: 2026-12-05. Baseline: `holdout-150`, run `1e1126d6-7e54-42f7-904c-eb30a7ad246b`, frozen at commit `8116123`.

## Verdict

**12 ranking problems, 0 content gaps.** Every expected answer already exists in the indexed corpus. No new answer entry is justified, no source was superseded, and the frozen suite and its labels are unchanged.

The distinction is answer quality, not exact-URI recall: a miss is only a documentation gap when the available answer is wrong, stale or absent. Here the knowledge is present in every case.

## Case-by-case evidence

| Case | Classification | Evidence |
|---|---|---|
| `holdout-020` Kotlin 2.2.20 release date | Ranking; retrieved doc answers | Top hit `kotlin-kb/official/docs/topics/releases.md` says **Released: September 10, 2025**, exactly as `whatsnew2220.md` does. JetBrains' official release blog and kotlinlang.org confirm the date. |
| `holdout-030` concurrency audit counts | Ranking; retrieved doc answers | Top hit `docs/audit/concurrency-findings.md` contains forbidden 12, handrolled 7, impure 10, errors 128 and the later post-refactor counts. `concurrency-audit.md` is not the only correct source. |
| `holdout-070` Nushell `to` command | Ranking; content present | `commands/docs/to.md` is indexed and lists the conversion subcommands. Retrieval returned `coming_to_nu.md` and the target was absent at candidate 50. That is a retrieval miss, not missing documentation. |
| `holdout-073` kap-detekt-rules dependency | Ranking; retrieved doc is more current | Top hit `agent-brain/build.gradle.kts` has `detektPlugins("io.github.damian-rafael-lattenero:kap-detekt-rules:5.5.0")`; the README example has 5.2.0. The retrieved answer is valid and newer. |
| `holdout-076` `where` signature | Ranking; content present | Official `where.md` gives command type keyword and signature `where {flags} (condition)`, confirmed by nushell.sh. It was candidate 37; `custom_commands.md` does not replace it, so this is a genuine ranking miss with the content already present. |
| `holdout-089` `wt` with no arguments | Ranking; content present | `Scripts/scripts/wt.nu` line 4 states that bare `wt` lists every worktree across fleet repos. It was candidate 17; the top Gradle document is irrelevant. |
| `holdout-091` custom commands instead of functions | Ranking; retrieved doc answers | `custom_commands.md` says custom commands are similar to functions but act as first-class commands. `programming_in_nu.md` says Nushell uses custom commands where other languages use functions. Both support the answer. |
| `holdout-094` int annotation | Ranking; retrieved doc answers | `nushell-kb/notes/typing-law.md` shows `k: int`, `let x: int = 5` and `const K: int = 7`. Official `int.md` gives annotation `int`, confirmed by nushell.sh. The official page was absent at candidate 50, but the answer was retrieved. |
| `holdout-110` Kotlin version in the catalog | Ranking; content present | `zcode-bot-kotlin/gradle/libs.versions.toml` has `kotlin = "2.4.21"`. It was candidate 20; the top testing document is irrelevant. |
| `holdout-117` spectator scan | Ranking; retrieved doc supplies the duration | `docs/runbook.md` says the spectator scans turn markers every 2 seconds. `daemon/Main.kt` defines `SPECTATOR_SCAN = 2.seconds`. The canonical code was candidate 4; the answer exists in both retrieved evidence and code. |
| `holdout-119` block variable scope | Ranking; retrieved doc answers | `types/other_types/block.md` explains that blocks do not close over variables and can access a mutable parent-scope variable. Official variable-scope documentation, confirmed on nushell.sh, says every block starts a new scope. The broader chapter was candidate 7. |
| `holdout-149` free/forgetful isomorphism | Ranking; content present | `free-forgetful.md` states `C(F x, c) ≅ D(x, U c)` and `Mon(F x, m) ≅ Set(x, U m)`; it was candidate 16. `adjunction.md` discusses the same free/forgetful structure without the exact formula. Milewski's public free/forgetful reference confirms the mathematics. No new doc is needed. |

## Web cross-checks

- Kotlin 2.2.20: JetBrains Kotlin blog and kotlinlang.org, 10 September 2025.
- Nushell `where`: nushell.sh command reference, keyword and `where {flags} (condition)`.
- Nushell integer: nushell.sh language guide, annotation `int`.
- Nushell scope: nushell.sh variable scope and block guides.
- Free/forgetful adjunction: Bartosz Milewski, "Free/Forgetful Adjunctions".

## Decision

Do not write answer docs for these cases. Do not edit `holdout-150`. Future retrieval work should be judged on a fresh blind sample; repairing these labels or duplicating their answers would turn the baseline into another curated suite.
