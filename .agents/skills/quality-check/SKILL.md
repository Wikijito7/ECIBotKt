---
name: quality-check
description: "CRITICAL: Load before opening, updating or handing off a pull request, and whenever the Detekt workflow is red. Runs the mandatory pre-PR gate (./gradlew build, ./gradlew detektBudget, ./gradlew test) one command at a time and defines what counts as evidence. Skipping it means an unmergeable PR, a budget breach discovered in CI, or a green claim with no run behind it."
---

## When to use me
- Before opening a pull request, or before pushing an update to an open one.
- Before handing a branch to review or declaring an implementation finished.
- When the `Check Code Quality` job in `.github/workflows/detekt.yaml` fails.
- When `./gradlew build` passes locally but the SonarCloud or Detekt workflow does not.
- After touching a module boundary, the Detekt config, or a dependency coordinate.

## Not intended for
- Writing or fixing production code → implement first, gate last.
- Fixing or editing test sources → the test-owner agent, never this gate.
- Style mechanics and refactoring patterns → `code-quality`.
- Module boundaries and wiring rules → `architecture`.
- Choosing or upgrading libraries → `dependencies`.

---

## The gate

Run all three, in this order, on the final state of the branch.

| # | Command | What it proves | Required result |
|---|---------|----------------|-----------------|
| 1 | `./gradlew build` | Compiles every module, runs `check` (which depends on `detektBudget`), runs tests, and builds the `:jda-runtime` fat JAR | `BUILD SUCCESSFUL` |
| 2 | `./gradlew detektBudget` | Repository-wide Detekt ceiling (40 findings) across the root project and every Detekt-enabled module | `Detekt repository-wide budget OK: N/40 findings (...)` |
| 3 | `./gradlew test` | Every module's test task | `BUILD SUCCESSFUL`, zero failed tests |

`build` already pulls `detektBudget` in through `check`, and `:jda-runtime`'s `build` depends on
`fatJar`. Run step 2 explicitly anyway: it is the only run that prints the per-project finding
breakdown the PR needs.

### Run them sequentially

One Gradle invocation at a time. Do not start `build` and `test` together, do not parallelise with
`&` or a background shell, and use `./gradlew test --no-parallel` when you want the guarantee in the
command itself.

The queue and voice tests await real state transitions; two Gradle runs sharing the daemon distort
those timings and produce failures that do not exist in the code. A flake caused by concurrent runs
costs more time than the serial gate.

### What counts as evidence

- Quote the exact command you ran and its final status line.
- For `detektBudget`, quote the breakdown, for example `root=0, :core=1, :configuration=0, ...`.
- A run from before your last edit is not evidence. Re-run after the final change.
- `./gradlew detekt` alone is not the gate: it reports per project and enforces `maxIssues` per
  project, not the repository-wide budget.
- `detektMain` / `detektTest` are experimental type-resolution tasks outside the gate. Their output
  is not a quality signal in either direction.

## Failure triage

| Symptom | Meaning | Action |
|---------|---------|--------|
| `Repository-wide Detekt budget exceeded: N findings (limit 40)` | Combined findings across scanned projects are over the ceiling | Fix the findings. Never raise the budget, add a baseline, exclude sources, or disable a rule. |
| `Missing Detekt XML report(s)` | A module task ran without the aggregate task | Re-run `./gradlew detektBudget`, which runs every project's `detekt` first |
| Compilation error under `src/main` | Your change | Fix it; the gate is blocking, not advisory |
| Test failure that reproduces on a clean run | Behaviour regression | Fix the implementation, or report it; do not edit tests to turn the gate green |
| `Could not resolve ...` / `NoClassDefFoundError` | Catalog or module dependency problem | `dependencies` |
| `the gateway-free commands module imported ...` from `ModuleGatewayImportTest` | Vendor leak into a neutral module | `architecture` |

## Gate rules

1. The budget is a repository-wide 40 findings with no baseline file, no `ignoreFailures`, and no
   broad source exclusions.
2. `autoCorrect = false`: Detekt reports, it never rewrites. Fix by hand or with the IDE.
3. `*.kts` build scripts are not part of Detekt's source sets; a green gate says nothing about them.
4. Never report a green gate you did not observe in this session.
5. Never modify `src/test/**` to make the gate pass; test changes belong to the test-owner agent.
6. This gate covers code, not documentation scope: do not add or delete guidance files while running
   it, and treat `.agents/skills/` plus the code as the authority when they disagree.

## Pre-PR checklist

- [ ] `./gradlew build` ran on the final commit and succeeded
- [ ] `./gradlew detektBudget` succeeded and the breakdown was read
- [ ] `./gradlew test` succeeded, run alone
- [ ] No new finding was suppressed, baselined or excluded
- [ ] New user-facing text goes through a `*MessageKeys` object, not a literal and not `LocalizationKeys`
- [ ] No test file and no source-tree boundary was touched to make the gate pass

## References
- `code-quality` — how to fix the findings this gate reports
- `architecture` — the module boundaries behind the build
- `dependencies` — resolution and classpath failures
- `build.gradle.kts` — `detektBudget` registration and the `detektFindingBudget` constant
- `config/detekt/detekt.yml`, `.github/workflows/detekt.yaml`, `.github/workflows/sonarcloud-analysis.yaml`
- Detekt configuration docs: https://detekt.dev/docs/introduction/configurations
