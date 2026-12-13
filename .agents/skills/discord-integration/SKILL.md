---
name: discord-integration
description: "CRITICAL: Load when adding or changing a slash command, button, autocomplete, modal or embed. JDA 6.7.0 lives only in :jda-runtime; neutral CommandHandler/CommandResponder carry the logic. Missing a registration or wiring step = the command never appears or never answers."
---

## When to use me
- Adding or changing a slash command, option, subcommand group or command family.
- Adding a button, autocomplete, modal or any interactive component.
- Composing an embed or a paginated message.
- Debugging "the command does not show up" or "the interaction was never acknowledged".
- Touching `:jda-runtime` adapters, routers, `JdaBootstrap`, voice or message mapping.

## Not intended for
- Adding or resolving translation keys → use `localization`
- Writing or fixing tests → use `testing`
- Build, Detekt or coverage gates → use `quality-check`

---

## Hard boundary: JDA stays in `:jda-runtime`

`:jda-runtime` is the only module allowed to import `net.dv8tion.*` (and the other vendors). Even
inside it, vendor imports are only legal in the declared adapter packages: `es.wokis.jda`,
`es.wokis.jda.command`, `es.wokis.jda.message`, `es.wokis.jda.player`, `es.wokis.jda.voice`. The
vendor-free packages (`es.wokis.jda.radio` is pure HTTP) must stay that way, and every other module
is gateway-neutral. Enforced by `src/test/kotlin/architecture/ImportBoundaryPolicyTest.kt` and
`ModuleGatewayImportTest.kt`.

- Neutral contracts: `core/src/main/kotlin/es/wokis/commands/neutral/`
- Neutral handlers: `commands/src/main/kotlin/es/wokis/commands/<area>/`
- JDA adapters: `jda-runtime/src/main/kotlin/es/wokis/jda/{command,player,radio,message,voice}/`

If a handler needs a gateway detail, extend the neutral contract (or add a port in `:core`) instead
of importing JDA.

## Command call path

```
SlashCommandInteractionEvent
  → JdaCommandRouter              # name → CommandHandler, runs off the JDA event thread
  → JdaCommandContextMapper       # → CommandContext
  → JdaCommandResponder           # → CommandResponder (one defer, one respond)
  → CommandHandler.handle(...)    # neutral decision-making in :commands
```

Routing is by `CommandHandler.name`; there is **no** `CommandHandlerService` and no `onExecute`
switch. `JdaCommandRouter` answers an unknown name with an ephemeral
`CommandMessageKeys.COMMAND_UNSUPPORTED` and a thrown handler error with
`CommandMessageKeys.COMMAND_FAILED_GENERIC`.

## Add a command — full checklist

A command needs **all** of these. Skipping any one means it never appears or never answers.

### 1. Name constants (`:commands`)

Add the command and option names to the matching definitions object, never a magic string:

```kotlin
object PlayerCommandDefinitions {
    const val SOUND_COMMAND_NAME = "sound"
    const val SOUND_OPTION_NAME = "name"
}
```

### 2. Localization keys

Add the key constants to the matching `*MessageKeys` object in `:core` and the strings to
`core/src/main/resources/lang/lang.yml` **and** `lang_es-ES.yml`. See the `localization` skill.

### 3. Neutral handler (`:commands`)

```kotlin
class SoundCommandHandler(
    private val actions: AudioContentActionsPort,
    private val localizationService: GuildLocalizationService,
) : CommandHandler {

    override val name: String = PlayerCommandDefinitions.SOUND_COMMAND_NAME

    override suspend fun handle(context: CommandContext, responder: CommandResponder) {
        val soundName = context.stringOptions[PlayerCommandDefinitions.SOUND_OPTION_NAME]
            ?.takeIf(String::isNotEmpty)
        if (soundName == null) {
            responder.respondLocalizedFormat(
                localizationService,
                PlayerMessageKeys.ERROR_NO_CONTENT_PROVIDED,
                context,
                PlayerCommandDefinitions.SOUND_OPTION_NAME,
            )
            return
        }
        val actor = responder.requireVoiceActor(context, actions, localizationService) ?: return
        actions.playSound(actor, soundName)
    }
}
```

`respondLocalized`, `respondLocalizedFormat` and `requireVoiceActor` live in
`commands/src/main/kotlin/es/wokis/commands/player/PlayerCommandSupport.kt`.

### 4. Neutral definition (`:commands`)

`CommandDefinition` carries the published shape and must already satisfy the gateway limits:

```kotlin
fun sound(localization: GuildLocalizationService): CommandDefinition = CommandDefinition(
    name = PlayerCommandDefinitions.SOUND_COMMAND_NAME,
    description = localization.getDefaultString(PlayerMessageKeys.SOUND_COMMAND_DESCRIPTION),
    stringOption = StringOptionDefinition(
        name = PlayerCommandDefinitions.SOUND_OPTION_NAME,
        description = localization.getDefaultString(PlayerMessageKeys.SOUND_COMMAND_INPUT_DESCRIPTION),
        required = true,
        autocomplete = true,
        descriptionLocalizations = localization.getLocalizations(
            PlayerMessageKeys.SOUND_COMMAND_INPUT_DESCRIPTION,
        ),
    ),
    descriptionLocalizations = localization.getLocalizations(PlayerMessageKeys.SOUND_COMMAND_DESCRIPTION),
)
```

Admin-only commands set `adminOnly = true`. Plain commands omit options; never mix a top-level
`stringOption` with `subcommands`/`subcommandGroups`.

### 5. JDA adapter + `registerIn` (`:jda-runtime`)

```kotlin
internal class JdaSoundCommand(
    handler: SoundCommandHandler,
    localizationService: GuildLocalizationService,
) : JdaNeutralPlayerCommand(handler, SoundCommandDefinitions.sound(localizationService))
```

`JdaNeutralPlayerCommand` defers publicly, delegates every decision to the neutral handler and
exposes `registerIn(registrar, guildId)`.

### 6. Composition root wiring (`JdaBootstrap.kt`)

One command needs **four** wirings:

**a) Handler list — routing**

```kotlin
router = buildCommandRouter(
    handlers = listOf(localeCommand, playCommand, controlCommand) + familyCommands + radioCommand,
    localizationService = localizationService,
)
```

**b) Definition publication**

The runtime is global-only: `CollectingCommandRegistrar` collects definitions and
`registerGlobalCommands` publishes one bulk overwrite after `purgeGuildCommands`. The guild id passed
to `registerIn` is the `COMMAND_COLLECTION_GUILD_ID` placeholder and is ignored.

```kotlin
registerPlayerCommands(registrar, COMMAND_COLLECTION_GUILD_ID, playCommand, controlCommand, familyCommands)
```

**c) Autocomplete — `buildAutocompleteRouter`** (only when an option sets `autocomplete = true`)

```kotlin
JdaAutocompleteRouter(
    listOf(
        LocaleAutocompleteHandler(),
        SoundAutocompleteHandler(soundsCatalog),
        RadioPlayAutocompleteHandler(radioCatalog),
        RadioCountryCodeAutocompleteHandler(radioCatalog),
    ),
)
```

**d) Components — `buildComponentRouter`** (only when the command renders buttons)

```kotlin
QUEUE_PAGINATION_IDS.map { id ->
    QueuePaginationHandler(id = id, actions = actions, viewFactory = queueViewFactory)
}
```

Modals go through `buildModalRouter`.

### 7. Tests

Handler tests belong to the module that owns the handler (`commands/src/test/kotlin/...`), adapter
tests to `jda-runtime/src/test/kotlin/...`. Prefer strict MockK. See the `testing` skill.

## Responder contract (violations are rejected, not retried)

- At most **one** successful `defer` and **one** successful `respond` per invocation.
- `respond` before `defer` is the immediate response; `CommandResponse.ephemeral` decides visibility.
- After `defer`, `respond` edits the deferred original and the visibility is fixed by `defer`.
- A second `defer`, a `defer` after `respond`, and a second `respond` are programming errors.
- A failed `defer` is terminal: `canRespond` becomes `false` and the router stops answering.

## Embeds and buttons — neutral views, not a gateway DSL

Build a `MessageView` in a view factory (`:commands`) and deliver it through the optional
`ViewCommandResponder` capability; `JdaMessageViewMapper` converts it to JDA payloads.

```kotlin
MessageView(
    embed = EmbedView(
        title = getString(PlayerMessageKeys.QUEUE_EMBED_TITLE, guildId, guildDefaultLocale),
        description = description,
        color = PLAYER_BRAND_COLOR,
        fields = listOf(EmbedFieldView(name = "\u2800", value = column, inline = true)),
        footer = footer,
    ),
    rows = listOf(
        ActionRowView(
            buttons = listOf(
                ButtonView(
                    componentId = ComponentId.QUEUE_PREVIOUS,
                    label = previousLabel,
                    emoji = "⬅",
                    style = ButtonStyle.SECONDARY,
                    disabled = currentPage == FIRST_PAGE,
                    payload = currentPage.toString(),
                ),
            ),
        ),
    ),
)
```

The handler must check the capability before replying with a view:

```kotlin
check(responder is ViewCommandResponder) {
    "The /queue reply is an embed, so the adapter must provide a view-capable responder"
}
responder.respond(viewFactory.createView(queue, FIRST_PAGE, context.guildId, context.guildLocale))
```

Reference implementation: `commands/src/main/kotlin/es/wokis/commands/player/QueueMessageViewFactory.kt`
and `player/src/main/kotlin/es/wokis/player/message/PlayerMessageViewFactory.kt`.

### Embed limits

| Element | Limit |
|---------|-------|
| Fields per embed | 25 |
| Field name | 256 chars |
| Field value | 1024 chars |
| Description | 4096 chars |
| Title | 256 chars |
| Inline fields per row | 3 |

## Components (buttons)

1. Add the id to the gateway-neutral `ComponentId` enum in
   `core/src/main/kotlin/es/wokis/message/ComponentId.kt`.
2. Implement `ComponentHandler` in `:commands`; `context.payload` is the `::` state suffix
   (`queue_next::2` → `"2"`).
3. Wire the handler in `buildComponentRouter`.

```kotlin
class QueuePaginationHandler(
    override val id: ComponentId,
    private val actions: PlayerActionsPort,
    private val viewFactory: QueueMessageViewFactory,
) : ComponentHandler {

    override suspend fun handle(context: ComponentContext, responder: ComponentResponder) {
        responder.deferEdit()
        val guildId = context.guildId ?: return
        // Same actor the invoking command built: guild, user, channel and guild default locale.
        val actor = PlayerActor(guildId, context.userId, context.channelId, context.guildLocale)
        val queue = actions.snapshot(actor) ?: return
        val page = adjacentPage(pageFromPayload(context.payload), id == ComponentId.QUEUE_NEXT, pageCount)
        responder.edit(viewFactory.createView(queue, page, guildId, context.guildLocale))
    }
}
```

`ComponentResponder` also exposes `showModal(view)`; a modal consumes the interaction, so no
`deferEdit`/`edit` may follow. Never invent a raw custom id: `JdaComponentRouter` ignores unknown
ids, and a button on a message without an embed is ignored too.

## Autocomplete

```kotlin
class SoundAutocompleteHandler(
    private val soundsCatalog: SoundsCatalogPort,
) : AutocompleteHandler {

    override val commandName: String = PlayerCommandDefinitions.SOUND_COMMAND_NAME
    override val optionName: String = PlayerCommandDefinitions.SOUND_OPTION_NAME

    override suspend fun handle(context: AutocompleteContext, responder: AutocompleteResponder) {
        responder.respond(soundsCatalog.soundNames().filter { it.contains(context.input, ignoreCase = true) })
    }
}
```

- `AutocompleteResponder.respond` takes the suggestion list; the adapter applies the gateway limit of
  25 choices (extra entries are truncated).
- The option must declare `autocomplete = true`, otherwise the client never asks.
- An unknown command/option pair is ignored; a failing handler is still acknowledged with an empty
  list (the client times out after 3s otherwise).

## Localization inside the gateway layer

```kotlin
val description = localizationService.getString(
    key = PlayerMessageKeys.PLAY_COMMAND_DESCRIPTION,
    guildId = guildId,
    guildDefaultLocale = guildDefaultLocale,
)
val localized = localizationService.getLocalizations(PlayerMessageKeys.PLAY_COMMAND_DESCRIPTION)
```

Use the neutral `LocaleCode` and the `guildId`/`guildDefaultLocale` parameters. There is no
`interaction.guildLocale`-style extension and no `LocalizationKeys` monolith.

## Voice channels

Voice lives behind `:core`'s `VoiceSessionPort`; `JdaVoiceSessionPort` implements it:

```kotlin
val audioManager = guild.audioManager
audioManager.setConnectionListener(waiter)
audioManager.setAutoReconnect(false)
audioManager.openAudioConnection(channel)
audioManager.setSendingHandler(JdaAudioSendHandler(source))
```

Audio frames come from the `:player` engine through JDA's `AudioSendHandler`; the send handler is
detached and the connection closed on cleanup. Do not construct voice connections inside handlers.

## Caching

Static remote data (for example radio country codes) is cached inside the JDA adapter that fetches
it: `JdaRadioCatalogPort` keeps country codes for one hour. Gateway-neutral ports stay cache-free so
handlers remain deterministic and easy to test.

## Best practices

1. Localize every user-facing string through `*MessageKeys` and `GuildLocalizationService`.
2. Keep every decision in the neutral handler; the adapter only translates and delegates.
3. Report failures through return values (`null`, `Boolean`, sealed results); an unusable guild must
   not throw.
4. Add ids to `ComponentId` instead of raw strings.
5. Derive the command surface from `CommandDefinition`; never publish ad-hoc JDA command data.
6. Test handlers against `CommandContext` + a strict `CommandResponder`, adapters against fakes.

## Troubleshooting

| Symptom | Likely cause |
|---------|--------------|
| Command missing in Discord | Definition never registered in `registerCommands` |
| "Unknown command" reply | Handler missing from the `buildCommandRouter` list, or `name` differs from the published name |
| Interaction silently ignored | Handler threw before `defer`/`respond`, or the router saw an unknown component id |
| Autocomplete never triggers | Option not published with `autocomplete = true`, or handler missing from `buildAutocompleteRouter` |
| Button does nothing | Id missing from `ComponentId`, handler missing from `buildComponentRouter`, or message has no embed |
| Embed reply fails with a capability error | Adapter responder does not implement `ViewCommandResponder` |

## References

- Neutral contracts: `core/src/main/kotlin/es/wokis/commands/neutral/`
- Message vocabulary: `core/src/main/kotlin/es/wokis/message/`
- JDA adapters and routers: `jda-runtime/src/main/kotlin/es/wokis/jda/`
- Composition root: `jda-runtime/src/main/kotlin/es/wokis/jda/JdaBootstrap.kt`
- Architecture guard: `src/test/kotlin/architecture/`
