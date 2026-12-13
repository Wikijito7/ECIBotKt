---
name: architecture
description: "CRITICAL: Load when adding or moving a module, package, command handler, port or piece of runtime wiring. Documents the six-module map, the hand-wired JdaBootstrap composition root, per-guild isolation and the nullable port error contract. Ignoring it means vendor imports leaking into neutral modules, duplicated or shared player state, or dependencies built inside handlers that fail the architecture tests."
---

## When to use me
- Adding, renaming or moving a Gradle module, package or source tree.
- Adding a command handler, a port interface, or an adapter that implements one.
- Wiring a new service, repository, engine or router into the runtime.
- Touching guild-scoped state: player engines, queues, voice sessions, message coordinators.
- Deciding where a user-facing string, DTO or message view belongs.
- Reading a failure from `ModuleGatewayImportTest`, `ImportBoundaryPolicyTest` or `SourceTreeScannerTest`.

## Not intended for
- Command registration, embeds, buttons and interaction plumbing → `discord-integration`.
- Adding or editing `lang.yml` keys and translations → `localization`.
- Style, Detekt findings and refactoring mechanics → `code-quality`.
- Dependency coordinates, versions and repositories → `dependencies`.
- Running the pre-PR gate → `quality-check`.

---

## Layer model

Presentation (Discord interactions) → Application (handlers, use cases) → Domain (neutral
contracts, DTOs, message views) → Infrastructure (JDA adapters, HTTP, Lavaplayer, persistence).

The gateway never leaks inward: neutral code depends on interfaces, and the JDA adapter depends on
both. There is no DI container anywhere in the graph.

## Module map

| Module | Owns | Neutral? |
|--------|------|----------|
| `:core` | `es.wokis.domain` (model values such as `GuildId`, locale), `es.wokis.commands.neutral` and `es.wokis.commands.player` contracts, `es.wokis.message` views, `es.wokis.localization` (`lang.yml` catalog and `*MessageKeys`), `es.wokis.voice` frames and ports, `es.wokis.chat` | Yes — no gateway, HTTP or audio vendor |
| `:configuration` | `es.wokis.services.config` (`ConfigBO`, `ConfigLoader`), `config_template.json` | Yes — framework independent |
| `:locale-persistence` | persisted guild locale at `es.wokis.data` and `es.wokis.repositories.locale` | Yes |
| `:player` | `es.wokis.player.engine` (Lavaplayer engine, factory, sources) and `es.wokis.player.message` views | No gateway; owns the audio vendor |
| `:commands` | one package per command under `es.wokis.commands.*`, each with its handler and its ports | Yes — no gateway, no audio vendor, no `org.koin` |
| `:jda-runtime` | `es.wokis.jda.*` adapters and routers, `JdaBootstrap`, `JdaPlayerRuntime`, the runnable fat JAR | Gateway lives here only |
| root project | `src/test/kotlin/architecture` guards plus build aggregation; no production sources | n/a |

Rules enforced by `ImportBoundaryPolicy`: JDA, JDA-KTX and libdave families are allowed only inside
the declared `es.wokis.jda`, `es.wokis.jda.command`, `es.wokis.jda.message`, `es.wokis.jda.player`
and `es.wokis.jda.voice` packages. `:commands` and `:configuration` are additionally scanned for
Lavaplayer, LavaSrc, JDA, libdave and `org.koin` imports. There is no legacy exception left: a
vendor import in a neutral module fails the test suite.

## Composition roots

`JdaBootstrap.kt` is the composition root for the whole application. It reads the shared config,
builds the locale repository and `GuildLocalizationService`, the radio catalog port over
`JdkRadioCatalogHttp`, the routers (`JdaCommandRouter`, `JdaComponentRouter`, `JdaModalRouter`,
`JdaAutocompleteRouter`), the command registrar and the cleanup hook, then starts JDA. Dependencies
are passed down as constructor parameters, never looked up.

`JdaPlayerRuntime.kt` is the second manual root, scoped to the player: it lazily builds one
`PlayerEngineFactory`, and from it one engine, one voice adapter and one message coordinator per
guild.

Rules:

1. Construct in the composition root, receive in the handler: `class RadioPlayCommandHandler(private val catalog: RadioCatalogPort, ...)`.
2. Declare the port in the neutral module that needs it, implement it under `es.wokis.jda.*` in
   `:jda-runtime`.
3. Never instantiate a service, repository, engine or client inside a handler, a view factory or an
   adapter constructor body.
4. Never add a DI container: no Koin modules, no service locator, no global registry. The root is
   the graph.
5. Substitution happens at the port, which is also how tests replace collaborators.

## Guild isolation

Every piece of per-guild state is keyed by the Discord guild id and created on demand:

```kotlin
private val engines = ConcurrentHashMap<Long, PlayerEngine>()

fun engineFor(guild: Guild): PlayerEngine = synchronized(lock) {
    check(!closed.get()) { "The JDA player runtime is closed" }
    engines.computeIfAbsent(guild.idLong) { factory.value.create() }
}
```

Rules:

1. One engine per guild, created by the shared `PlayerEngineFactory` with `ownsManager = false`, so
   closing one guild cannot shut down another guild's audio.
2. `computeIfAbsent` under a lock, inside a `ConcurrentHashMap`; never a bare `get`/`put` race.
3. Serialize the work that belongs to one guild — the voice adapter takes a per-guild dispatcher
   built with `Dispatchers.Default.limitedParallelism(1)`.
4. Never store guild state in an `object`, a top-level `val`, or an unkeyed cache.
5. Never share one `AudioPlayer` across guilds.
6. Shutdown is idempotent and closes the factory exactly once, after the per-guild engines
   (`JdaBootstrapCleanup`).

## Error contract

`RemoteResponse` is gone. The shared `Success`/`Error` wrapper was removed together with the legacy
runtime, so no service returns it and no new code may reintroduce it.

Failure is expressed in the port signature instead:

- A lookup returns `null` for an expected failure and for a transport or decode error.
- A collection-returning lookup returns `List<T>?`: `null` means the lookup failed, an empty list
  means it succeeded and found nothing.
- Exceptions are not part of a port's contract; the adapter catches them, logs at debug level, and
  returns the null branch.
- `CancellationException` is rethrown, never swallowed:

```kotlin
private suspend fun <T> lookup(block: suspend () -> T): T? = try {
    block()
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Exception) {
    LOG.debug("The radio catalog lookup failed ({})", error.javaClass.simpleName)
    null
}
```

The handler owns the branch: a `null` becomes the not-found or empty view the responder renders.
Do not wrap a port result in a new sealed hierarchy per call site; widen the port signature instead.

## Localization

User-facing text never appears as a literal. Keys live in `*MessageKeys` objects under
`core/src/main/kotlin/es/wokis/localization/` (`CommandMessageKeys`, `LocaleMessageKeys`,
`PlayerMessageKeys`, `RadioMessageKeys`, `RadioPaginationMessageKeys`), backing `lang.yml`.

`LocalizationKeys` no longer exists; a reference to `LocalizationKeys.RADIO_PLAY_FOUND` is stale and
must become `RadioMessageKeys.RADIO_PLAY_FOUND`.

```kotlin
responder.respondLocalized(localizationService, RadioMessageKeys.RADIO_PLAY_FOUND, context)

val title = localizationService.getStringFormat(
    key = PlayerMessageKeys.PLAYER_TITLE,
    guildId = context.guildId,
    guildDefaultLocale = context.guildLocale,
    arguments = arrayOf(guildName),
)
```

Resolution order is: persisted guild locale, then the adapter-supplied guild default, then `en-US`.
Never resolve from a user or client locale.

## Extension functions

Add behaviour to types you do not own through extensions rather than utility classes:

```kotlin
fun CommandContext.requireGuild(): GuildId = guildId ?: error("This command requires a guild")
fun RadioStation.getDisplayName(): String = name.trim()
```

Keep them in the module that owns the receiver type.

## Critical rules

1. Never mix layers: a handler may not import a JDA type, an HTTP client or an audio vendor type.
2. Constructor injection only, from a composition root.
3. Handle failure through the port contract; never let an expected failure escape as an exception.
4. Localize every user-facing string through `*MessageKeys`.
5. Key all per-guild state by guild id and clear it on shutdown.
6. New business logic needs unit tests at the port boundary.

## References
- `discord-integration` — registration, routing, embeds and interaction adapters
- `localization` — catalog keys, translations and formatting
- `code-quality` — refactoring mechanics that keep these boundaries
- `dependencies` — why only `:jda-runtime` declares JDA
- `settings.gradle.kts`, `jda-runtime/src/main/kotlin/es/wokis/jda/JdaBootstrap.kt`
- `src/test/kotlin/architecture/ImportBoundaryPolicy.kt`, `ModuleGatewayImportTest.kt`
