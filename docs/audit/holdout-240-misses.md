# Held-out 240: audit of the 16 canonical misses

Date: 2026-12-05. Baseline: `holdout-240`, run `4c3d4545-4288-4329-b55b-61cd45c919ee`, frozen before retrieval.

## Verdict

**16 ranking problems, 0 content gaps.** No answer is wrong, stale or absent from the corpus. No new entry, supersession or label edit is justified.

## Evidence by case

| Case | Evidence and classification |
|---|---|
| `holdout-240-013` Nushell continue | Top hit `commands/docs/continue.md` directly answers "Continue a loop from the next iteration" and gives the signature and loop-only restriction. Ranking only; the language-guide target is a second correct source. |
| `holdout-240-026` job spawn | `reactive-jobs.md`, `background_jobs.md` and the official `job spawn` reference cover spawning and the returned job id. Nushell's public reference confirms the id return. Content present at candidate 4. |
| `holdout-240-040` kap-arrow coordinate | `kap/docs/modules/kap-arrow.md` owns the Gradle coordinate; the top migration document discusses kap 4.1.0 but is not the coordinate reference. Target present at candidate 39: ranking, not missing content. |
| `holdout-240-046` plugin aliases | `zcode-bot-kotlin/build.gradle.kts` explicitly declares `alias(libs.plugins.kotlin.jvm)`, `alias(libs.plugins.kotlin.serialization)` and `alias(libs.plugins.detekt)`. It is indexed but was absent at candidate 50. A true retrieval miss with no documentation gap. |
| `holdout-240-048` fmap signature | Top hit `making-our-own-types-and-typeclasses.md` contains `class Functor f where; fmap :: (a -> b) -> f a -> f b`. The retrieved answer is exact. |
| `holdout-240-053` describe 42 | `types_of_data.md` gives `42 | describe` and `int`; it was candidate 21. The top custom-commands page does not answer, so this is a ranking miss, not a content gap. |
| `holdout-240-079` brain Kotlin version | `agent-brain/gradle/libs.versions.toml` has `kotlin = "2.4.21"`, present at candidate 18. The top JUnit document is irrelevant. |
| `holdout-240-091` Kotlin 2.3.20 date | `whatsnew2320.md` and the release history record March 16, 2026; JetBrains' official release blog confirms it. The release-history top hit is valid evidence. |
| `holdout-240-142` natural transformation component | Top `yoneda.md` explains the component `α_a` and `α_a(id_a)`; Milewski's natural-transformations chapter was candidate 2. Content present and retrieved evidence is relevant. |
| `holdout-240-169` census.nu | `hub-architecture-2026-11-24.md` says census walks the roots and lists the skipped PATTERNS (`venv/`, `archive/`, `build/`, `node_modules/`, `.git/`, `.worktrees/`, `nushell-fp/`, `official/`, and others). Present at candidate 6. |
| `holdout-240-174` category components | Milewski chapter 1 says a category consists of objects and arrows (morphisms), also confirmed by the public chapter. Present at candidate 21; top monoid-object note is not the right source. |
| `holdout-240-175` append in Python | `nushell_map_imperative.md` maps `append` to `list.append` and `set.add`; nushell.sh confirms the same table. Present at candidate 32. |
| `holdout-240-182` split subcommands | `commands/docs/split.md` lists split chars, column, row and the other split forms; nushell.sh agrees. Present at candidate 11. |
| `holdout-240-224` kap-resilience dependency/platforms | `kap-resilience.md` states "Depends on: kap-core" and lists JVM, JS IR, WASM JS, Linux X64, macOS and iOS targets. Present at candidate 7. |
| `holdout-240-227` dataframe plugin | `dataframes.md` states the feature requires the Polars plugin and points to installation instructions; public command docs name `nu_plugin_polars`. It was candidate 1 but not promoted into the final top five, a selection/ranking failure. |
| `holdout-240-235` kapt versus KSP | `jvm-annotation-processors.md` owns the guidance. Current official Android guidance says kapt is in maintenance mode and KSP is preferred for processors that support it; kapt remains for unsupported processors. Content present at candidate 11. |

## Decision

Do not create answer docs and do not modify `holdout-240`. These cases are evidence for future ranking or selection work, not missing knowledge. Duplicating their answers would damage both the corpus and the blind baseline.
