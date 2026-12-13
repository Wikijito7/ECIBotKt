---
name: testing
description: "CRITICAL: Load when writing, changing or debugging Kotlin tests. JUnit 5 + Kotlin Test + strict MockK + kotlinx-coroutines-test. relaxed mocks or a missing coEvery silently hide real behavior and turn tests into decoration."
---

## When to use me
- Writing unit tests for a neutral handler, router, service, port or view factory.
- Fixing a failing or flaky test.
- Deciding how to mock a dependency or a suspend function.
- Adding tests for a new command, component, autocomplete or localization key.

## Not intended for
- Running the full pre-PR gate → use `quality-check`
- JDA wiring details under test → use `discord-integration`
- Translation key design → use `localization`
- Reviewing test quality → use `code-review`

---

## Stack

| Concern | Library |
|---------|---------|
| Test framework | Kotlin Test on the JUnit 5 platform (`useJUnitPlatform()`) |
| Annotations | `org.junit.jupiter.api.Test` |
| Mocking | MockK `1.14.2` |
| Coroutines | `kotlinx-coroutines-test` (`runTest`) |
| Parameterized data | `junit-jupiter-params` (root project only) |
| Coverage | JaCoCo reports per module |

Dependencies are declared per module. `:core` has **no MockK** on its test classpath — write small
hand-rolled fakes there instead of adding a dependency. MockK is available in `:configuration`,
`:locale-persistence`, `:player`, `:commands`, `:jda-runtime` and the root project.

## Where tests live

```
core/src/test/kotlin/es/wokis/                 # domain, localization, message, voice, neutral commands
commands/src/test/kotlin/es/wokis/commands/    # neutral handlers and view factories
player/src/test/kotlin/es/wokis/player/        # engine, queue, message factories
configuration/src/test/kotlin/es/wokis/services/config/
locale-persistence/src/test/kotlin/es/wokis/repositories/locale/
jda-runtime/src/test/kotlin/es/wokis/jda/      # JDA adapters, routers, mapping
src/test/kotlin/architecture/                  # import-boundary architecture tests
```

A neutral handler's test lives with the handler (`:commands`), never in `:jda-runtime`. Adapter tests
belong to the adapter.

## Test shape

```kotlin
class SoundCommandHandlerTest {

    private val actions: AudioContentActionsPort = mockk()
    private val soundsCatalog: SoundsCatalogPort = mockk()
    private val messagePort: PlayerMessagePort = mockk()
    private val localization = PlayerLocalizationFixture()
    private val handler = SoundCommandHandler(actions, soundsCatalog, localization.service, messagePort)

    @Test
    fun `Given a missing name When sound runs Then reply the required field error`() = runTest {
        // Given
        val responder = strictResponder()

        // When
        handler.handle(commandContext(options = emptyMap()), responder)

        // Then
        coVerify(exactly = 1) {
            responder.respond(CommandResponse(localization.englishFormat(PlayerMessageKeys.ERROR_NO_CONTENT_PROVIDED, "name")))
        }
        coVerify(exactly = 0) { actions.isVoiceAvailable(any()) }
    }
}
```

Name tests `Given <context> When <action> Then <expected result>` in backticks. One behavior per
test. No test depends on another test's state.

## Mocking rules

### Strict by default — `mockk()` only

```kotlin
private val actions: PlayerActionsPort = mockk()
private val responder: CommandResponder = mockk()

coEvery { responder.defer(ephemeral = false) } just Runs
coEvery { actions.isVoiceAvailable(any()) } returns true
```

Every call is stubbed explicitly. An unexpected call is a test failure, which is the point: it
surfaces accidental extra gateway calls and changed collaboration.

### `relaxed = true` is legacy tech debt, not a pattern

It exists in two older JDA test files only (`JdaRadioCommandTest`, `JdaPlayerMessagePortTest`).
Do not add new relaxed mocks, and prefer removing them when you touch those tests — a relaxed mock
returns `""`/`0`/`null` for anything unstubbed, so assertions can pass for the wrong reason.

### Function table

| Function | Use for |
|----------|---------|
| `every { }` | Regular (non-suspend) functions |
| `coEvery { }` | Suspend functions |
| `verify { }` / `coVerify { }` | Call verification |
| `coJustRun { }` | Stub a suspend `Unit` function |
| `coVerifyOrder { }` | Order-sensitive flows (defer → respond → edit) |
| `mockk(relaxed = true)` | **Legacy only** — do not add |

### Command boundary

Never mock a gateway type in a handler test. Use the neutral contracts:

```kotlin
val context = CommandContext(
    commandName = "play",
    guildId = GuildId(1u),
    channelId = ChannelId(2u),
    userId = UserId(3u),
    locale = null,
)
val responder = mockk<CommandResponder>()
coEvery { responder.defer(ephemeral = false) } just Runs
```

Shared fixtures live in
`commands/src/test/kotlin/es/wokis/commands/player/CommandTestFixtures.kt`:
`strictResponder()`, `RecordingCommandResponder`, `commandContext(...)`, `playerActor(...)`,
`PlayerLocalizationFixture`.

### Localization in tests

Do not stub `GuildLocalizationService` with `every { getString(any(), any()) } returns "x"` —
method signatures now take `guildId` and `guildDefaultLocale`. Prefer the real service with a test
catalog (`PlayerLocalizationFixture`) or stub the exact key:

```kotlin
coEvery {
    localizationService.getString(PlayerMessageKeys.QUEUE_EMBED_TITLE, guildId, guildLocale)
} returns "Sound queue"
```

### Ports and remote data

Mock the port, not the network. Handlers talk to ports (`RadioCatalogPort`, `PlayerActionsPort`,
`PlayerMessagePort`, ...), so every outcome is an explicit stub:

```kotlin
coEvery { radioCatalog.stationPage(1) } returns null                    // upstream failure
coEvery { radioCatalog.findStation("lofi") } returns null               // no match
coEvery { actions.moveNext(actor, "track") } returns NextTrackResult.QueueEmpty
coEvery { actions.isVoiceAvailable(actor) } returns false               // precondition fails
```

## Coroutines

Every suspend test uses `runTest`:

```kotlin
@Test
fun `Given a queue When page next is clicked Then edit the next page`() = runTest {
    handler.handle(context, responder)
}
```

`runBlocking` is the exception, not the rule: the real-time voice tests
(`JdaVoiceSessionPortTest`, `JdaAudioSendHandlerTest`) use it because they drive blocking JDA
send-thread callbacks and latches outside virtual time. Business-logic tests never do.

## Coverage

Coverage is reported, not enforced by a Gradle threshold:

```bash
./gradlew jacocoTestReport          # every module; subprojects write build/reports/jacoco/test/html
./gradlew :commands:jacocoTestReport
open commands/build/reports/jacoco/test/html/index.html
```

The root report is aggregated for SonarCloud (`build/reports/jacoco/test-results/jacocoTestReport.xml`,
HTML in `build/jacocoHtml`). There is no fixed percentage gate in the build, so do not claim one:
cover the behavior and the failure paths you changed. Adapter code that only forwards to the gateway
is lower value than handler decisions.

## Running tests

```bash
./gradlew test                                  # every module + architecture tests
./gradlew :commands:test                        # one module
./gradlew :commands:test --tests "es.wokis.commands.sound.*"
./gradlew :jda-runtime:test --tests "*Router*"
./gradlew :test --tests "architecture.*"         # import boundaries only
```

The root `test` task is part of `check`, and `check` also depends on `detektBudget`.

## Failure paths worth a test

1. Missing guild (`guildId == null`) and missing voice channel.
2. Missing/blank option, unknown sound or radio, empty queue.
3. A failing or `null`-returning port (unknown station, unreachable guild, empty snapshot).
4. Failed `defer` where `canRespond` becomes `false`.
5. Double response or response after defer (assert the contract, not just the happy path).
6. Localization fallback: persisted locale, guild default, `en-US`.

## Troubleshooting

| Symptom | Cause / fix |
|---------|-------------|
| `No answer found` | Suspend function stubbed with `every` — use `coEvery` |
| `no answer found for ...` on a `Unit` suspend | Use `coJustRun` or `coEvery { } just Runs` |
| `verify was not called` | Verification on a suspend call — use `coVerify` |
| Test hangs | Coroutine never completes inside `runTest` |
| MockK missing in `:core` | Use a fake; do not add the dependency |
| Unnecessary stubbing failure | The code path under test changed — remove or move the stub |

## References

- Shared fixtures: `commands/src/test/kotlin/es/wokis/commands/player/CommandTestFixtures.kt`
- Architecture tests: `src/test/kotlin/architecture/`
- MockK docs: https://mockk.io/
- Coroutines test: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-test/
- JUnit 5: https://junit.org/junit5/docs/current/user-guide/
