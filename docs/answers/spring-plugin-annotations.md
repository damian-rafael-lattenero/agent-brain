# Spring annotations recognized by the kotlin-spring plugin

**Canonical answer for:** `more-5` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Which Spring annotations does the `kotlin-spring` compiler plugin support to make classes and members open?

## Answer

The plugin makes a class and its members `open` when the class carries any of:

- `@Component`
- `@Async`
- `@Transactional`
- `@Cacheable`
- `@SpringBootTest`

It also follows meta-annotations, so `@Configuration`, `@Controller`, `@RestController`, `@Service` and `@Repository` become open because Spring meta-annotates them with `@Component`.

## Evidence

- `kotlin-kb/official/docs/topics/compiler-plugins/kotlin-spring-plugin.md`.
