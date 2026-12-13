---
name: dependencies
description: "CRITICAL: Load when adding, bumping or removing a library, or when the build cannot resolve a classpath. Documents gradle/libs.versions.toml as the only source of coordinates, JDA 6.7.0 confined to :jda-runtime, the no-local-JAR rule, the retired Koin wiring and the :jda-runtime:fatJar artifact. A stray JAR, a duplicated version or a reintroduced DI container breaks the build and the architecture tests."
---

## When to use me
- Adding a library, plugin or annotation processor.
- Bumping or removing a version in `gradle/libs.versions.toml`.
- Editing any `build.gradle.kts` dependency block.
- Diagnosing `Could not resolve`, `NoClassDefFoundError`, `ClassNotFoundException` or a duplicated
  class on the runtime classpath.
- Producing the runnable artifact.

## Not intended for
- Dependency injection design and wiring → there is none; see `architecture`.
- Detekt, formatting and refactor rules → `code-quality`.
- Running the full gate and reporting it → `quality-check`.
- Command/registration code → `discord-integration`.

---

## The version catalog is the only source

`gradle/libs.versions.toml` holds every coordinate and version. Build scripts reference it through
type-safe accessors; they never inline a version.

```toml
[versions]
kotlin = "2.3.10"
jda = "6.7.0"
lavaplayer = "2.2.7"

[libraries]
jda = { module = "net.dv8tion:JDA", version.ref = "jda" }
lavaplayer = { module = "dev.arbjerg:lavaplayer", version.ref = "lavaplayer" }

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
```

```kotlin
dependencies {
    implementation(libs.jda)
    implementation(libs.lavaplayer)
}
```

Adding a library takes two edits: an alias in the catalog, then the dependency in the module that
uses it. Never add a dependency to the root project to make it visible elsewhere — the root project
has no production sources and only aggregates the build.

## Current stack

| Area | Coordinate | Version | Where declared |
|------|------------|---------|----------------|
| Discord gateway | `net.dv8tion:JDA` | 6.7.0 | `:jda-runtime` only |
| Voice encryption | `moe.kyokobot.libdave:api` / `impl-jni` / `adapter-jda` + natives | 0.2.0 | `:jda-runtime` |
| Audio | `dev.arbjerg:lavaplayer` | 2.2.7 | `:player` |
| Audio sources | `dev.lavalink.youtube:v2` | 1.18.2 | `:player` |
| Extra sources | `com.github.topi314.lavasrc:lavasrc` | 4.8.3 | `:player` |
| Serialization | `org.jetbrains.kotlinx:kotlinx-serialization-json` | 1.8.1 | `:configuration`, `:locale-persistence`, `:jda-runtime` |
| Coroutines | `org.jetbrains.kotlinx:kotlinx-coroutines-core` | 1.10.1 | `:core` consumers, `:player`, `:commands`, `:locale-persistence`, `:jda-runtime` |
| Logging | `org.slf4j:slf4j-api` / `slf4j-simple` | 2.0.17 | API in libraries, binding only at runtime |
| Testing | `kotlin-test`, `mockk` 1.14.2, `kotlinx-coroutines-test` 1.10.1, `junit-jupiter-params` 5.13.0 | as pinned | each module |
| Static analysis | `io.gitlab.arturbosch.detekt` + `detekt-formatting` | 1.23.8 | root and every module |
| Coverage / reporting | `jacoco` 0.8.12, `sonarqube` 6.0.1.5171 | as pinned | root and every module |

Rules that follow from the table:

1. Only `:jda-runtime` declares JDA. Every other module stays gateway-neutral, and importing
   `net.dv8tion` outside `es.wokis.jda.*` fails the architecture tests.
2. HTTP work in `:jda-runtime` uses the JDK `java.net.http.HttpClient`; no HTTP client library is on
   the classpath today. The Ktor aliases in the catalog are leftovers with no module dependency —
   do not assume Ktor is available, and do not add it back without a decision that says why.
3. Use the `libdaveV2*` aliases. The `libdave` / `libdave-natives` 0.1.x aliases are legacy and
   wired to nothing.
4. Logging binds at runtime: libraries depend on `slf4j-api`, tests and applications add
   `slf4j-simple` as `runtimeOnly` / `testRuntimeOnly`.

## No DI container

There is no Koin, no service locator and no static registry. `jda-runtime/.../JdaBootstrap.kt`
constructs the object graph by hand, and `JdaPlayerRuntime` does the same for the player.

- The `koin`, `koin-bom` and `koin-core` catalog aliases are legacy entries with no consumer. Do not
  wire them, do not add `implementation(libs.koin.core)`, and do not introduce Koin modules.
- `org.koin` is denied in `:commands` and `:configuration` by `ModuleGatewayImportTest`.
- A new collaborator means a constructor parameter plus one line in the composition root, not a
  container module.

## No local JARs

Coordinates resolve from public repositories: `mavenCentral`, plus `maven.lavalink.dev/releases` and
`maven.topi.wtf/releases` for the Lavaplayer source providers.

- Never add `implementation(files("libs/foo.jar"))`, a checked-in JAR, or a `flatDir` repository.
- If a library is not on those repositories, stop and raise it instead of vendoring the artifact.
- Pin exact versions in the catalog. No `+`, no `latest.release`, no ranges.

## Build and artifact commands

| Task | Command |
|------|---------|
| Refresh resolution | `./gradlew --refresh-dependencies` |
| Inspect the graph | `./gradlew dependencies --configuration runtimeClasspath` |
| Full build (also runs Detekt budget and tests) | `./gradlew build` |
| Runnable fat JAR | `./gradlew :jda-runtime:fatJar` |
| Run locally | `./gradlew :jda-runtime:run` |

### The fat JAR

`:jda-runtime:fatJar` is the single runnable artifact: it unpacks `runtimeClasspath` with
`duplicatesStrategy = EXCLUDE` and sets `Main-Class` to `es.wokis.jda.JdaBootstrapKt`. The module's
`build` task depends on it, so `./gradlew build` produces it. The runtime reads `./data` and
`./audio` relative to the working directory, which is why both `run` and any packaged launch must
start from the repository root.

## Troubleshooting

| Symptom | Cause | Fix |
|---------|-------|-----|
| `NoClassDefFoundError: kotlinx/datetime/Instant` | Missing dependency in the owning module | Add it to that module's `build.gradle.kts` through the catalog |
| `ClassNotFoundException: ...` at runtime but not in tests | `implementation` where the type appears in a public signature, or a binding only on the test classpath | Use `api` for exposed types; add the runtime binding as `runtimeOnly` |
| `Duplicate class` on the fat JAR | Two artifacts ship the same class | Inspect the graph, exclude the duplicate in the catalog entry, keep `duplicatesStrategy = EXCLUDE` |
| `Could not find net.dv8tion:JDA:...` | Repository or version typo | Verify the catalog alias and the module's `repositories` block |
| Detekt starts flagging `build.gradle.kts` | Impossible: `*.kts` is outside Detekt source sets | Re-check what actually failed |

Version conflicts: inspect `./gradlew dependencies --configuration runtimeClasspath` for the resolved
winner, then pin the version in the catalog rather than forcing it in a module.

## Rules

1. Catalog first, module second; never an inline coordinate or version.
2. Declare in the owning module; the root aggregator declares no runtime libraries.
3. Keep JDA and libdave inside `:jda-runtime`; keep audio vendors inside `:player`.
4. Use `api` only when a type crosses the module boundary in a public signature.
5. Pin exact versions.
6. After any dependency change run `./gradlew build`: resolution, compilation, the Detekt budget and
   the tests all have to agree.

## References
- `architecture` — module boundaries that decide where a dependency may live
- `quality-check` — the gate to run after a dependency change
- `code-quality` — Detekt and formatting that a new dependency must not break
- `gradle/libs.versions.toml`, `settings.gradle.kts`, `jda-runtime/build.gradle.kts`
- Gradle version catalogs: https://docs.gradle.org/current/userguide/version_catalogs.html
