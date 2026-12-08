# Fields for the task-manager-demo Spring Boot project

**Canonical answer for:** `more-24` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What fields and options are specified when creating the `task-manager-demo` Spring Boot project in IntelliJ IDEA?

## Answer

In **File | New | Project | Spring Boot**, the tutorial specifies:

- **Name:** `task-manager-demo`
- **Language:** Kotlin
- **Type:** Gradle - Kotlin (build system and DSL)
- **Package name:** `org.jetbrains.kotlin.taskmanagerdemo`
- **JDK:** `jbr-21`
- **Java:** `17`

Then choose the latest stable Spring Boot version and add the **Web | Spring Web** dependency.

## Evidence

- `kotlin-kb/official/docs/topics/ai/spring-boot-claude.md`.
