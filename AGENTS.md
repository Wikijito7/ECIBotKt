# AGENTS.md — ECIBotKt

ECIBotKt is a Kotlin/JVM Discord bot (music playback, internet radio, TTS and local sound clips) built as a Gradle multi-module project: the domain, command handlers, player engine, configuration and locale persistence are gateway-neutral modules, and `:jda-runtime` is the only module allowed to touch JDA. It targets Kotlin 2.3.10 on JDK 21 with JDA 6.7.0, kotlinx.serialization and kotlinx.coroutines, and has **no DI container** — `jda-runtime/.../JdaBootstrap.kt` is the composition root that constructs every dependency by hand.

## Module map

| Module | Responsibility | Depends on |
|--------|----------------|------------|
| `:core` | Domain values/use cases, localization catalog + `*MessageKeys`, neutral command contracts (`CommandHandler`, `CommandResponder`, `CommandDefinition`), `MessageView` vocabulary, voice/player/chat ports | — |
| `:configuration` | Shared JSON configuration contract, template and loader (`ConfigLoader`) | — |
| `:locale-persistence` | Persisted per-guild locale repository (JSON on disk) | `:core` |
| `:player` | Lavaplayer engine, queue, track resolution, player message views | `:core`, `:configuration` |
| `:commands` | Gateway-neutral command handlers, autocomplete handlers, component handlers and view factories | `:core`, `:player` |
| `:jda-runtime` | JDA adapters and routers, `JdaBootstrap`, voice bridge, runnable application and fat JAR | all of the above |
| root project | No production sources: aggregates build, Detekt budget, coverage and the **architecture tests** | — |

Architecture tests live in `src/test/kotlin/architecture/` and enforce the import boundaries:
gateway/audio vendor imports are only legal inside the `:jda-runtime` adapter packages, and the
neutral modules must stay gateway-free. Do not weaken or bypass them.

Runtime data (token, `config.json`, guild locales, audio) is read from the repository root working
directory (`./data`, `./audio`); `:jda-runtime:run` is already configured with that working
directory.

## Build and quality

| Task | Command |
|------|---------|
| Full build | `./gradlew build` |
| Tests | `./gradlew test` |
| Detekt budget gate | `./gradlew detektBudget` |
| Coverage report | `./gradlew jacocoTestReport` |
| Runnable fat JAR | `./gradlew :jda-runtime:fatJar` |
| Run locally | `./gradlew :jda-runtime:run` |
| Module tests | `./gradlew :commands:test --tests "es.wokis.commands.sound.*"` |

- `check`/`build` depend on `detektBudget`; the gate fails above **40** combined findings across the
  root project and every Detekt-enabled module.
- Detekt runs with `autoCorrect = false`. Fix findings by hand; never add a baseline, exclude
  sources, raise the budget or disable a rule.
- Tests run on the JUnit 5 platform with Kotlin Test, strict MockK and `kotlinx-coroutines-test`.

## Conventions

1. Constructor injection only; only `JdaBootstrap` constructs services. No Koin, no service
   locator, no static lookups.
2. Handlers in `:commands` receive `CommandContext` + `CommandResponder` and must never import a
   gateway type.
3. One `defer` and one `respond` per interaction; the adapter responders enforce it.
4. Every user-facing string goes through `*MessageKeys` + `GuildLocalizationService`; YAML lives in
   `core/src/main/resources/lang/`.
5. Non-trivial behavior comes with unit tests in the owning module.
6. Public API stays gateway-neutral; replace a leak with a port rather than importing JDA.

## Skills index

Load the matching skill before working in its area.

| Skill | Load when |
|-------|-----------|
| `quality-check` | Before opening or updating a PR, or when the Detekt workflow is red — runs the mandatory build/Detekt/test gate. |
| `architecture` | Adding, moving or wiring a module, port, adapter or package; changing layer boundaries. |
| `code-quality` | Writing or refactoring production code, formatting, Detekt rules, naming, complexity. |
| `dependencies` | Adding, bumping or removing a library; editing `gradle/libs.versions.toml` or a module build file. |
| `discord-integration` | Adding/changing a slash command, button, autocomplete, modal, embed or voice wiring; debugging "command never appears". |
| `localization` | Adding any user-facing string, command description, embed text or button label; adding a language. |
| `testing` | Writing, changing or debugging tests; choosing mocks or coverage targets. |

Skill files: `.agents/skills/<skill>/SKILL.md`.

## Local-only memory

`.memory/` is git-ignored scratch space (status notes, learning log). It is **not** documentation:
never cite it as a source of truth, never commit it, and do not assume another checkout has it.
Authoritative project knowledge lives in this file, `.agents/skills/` and the code.

## Migration context

The Kord → JDA migration history, phase gates and adapter-boundary decisions are recorded in
`docs/migrations/kord-to-jda.md`. The skills in `.agents/skills/` are the consolidated successor of
the topic guides in `.github/instructions/`; when the two disagree, the skills and the code win.
