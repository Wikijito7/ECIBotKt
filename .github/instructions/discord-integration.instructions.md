# Discord Integration Instructions

## Discord Library: JDA

This project uses **JDA 6.7.0** for Discord API interaction. `:jda-runtime` is the only module that
touches gateway types; every other module stays gateway-neutral.

## Core Concepts

### Bot Setup

`JdaBootstrap.kt` owns the connection: it builds one `JDA` client, registers the routers as
listeners, awaits readiness, applies presence and publishes the global command set.

```kotlin
client.awaitReady()
applyPresence(client, config.debug)
publishReadyState(client, commands, config.debug)
client.awaitShutdown()
```

### Command Registration

Adding a new Discord command to ECIBotKt requires registration in **multiple places**. Missing any step will cause the command to not work.

#### Complete Checklist for New Commands

When adding a command like `/sound`, you MUST complete ALL these steps:

**1. Command Name (CommandName.kt)**

Add the command name to the sealed class:

```kotlin
sealed class CommandName(val commandName: String) {
    data object Play : CommandName("play")
    data object Sound : CommandName("sound")  // <-- ADD THIS
    data object Queue : CommandName("queue")
    // ...
}
```

**2. Localization Keys (LocalizationKeys.kt)**

Add keys for command description and arguments:

```kotlin
object LocalizationKeys {
    const val SOUND_COMMAND_DESCRIPTION = "sound_command_description"
    const val SOUND_COMMAND_INPUT_DESCRIPTION = "sound_command_input_description"
    // ...
}
```

**3. Localization Strings**

Add translations in both language files:

**lang.yml** (English):
```yaml
sound_command_description: Plays a local sound by name
sound_command_input_description: Name of the local sound to play
```

**lang_es-ES.yml** (Spanish):
```yaml
sound_command_description: Reproduce un sonido local por nombre
sound_command_input_description: Nombre del sonido local a reproducir
```

**4. Command Implementation**

Create the gateway-neutral handler in the matching package (`:commands`):

```kotlin
package es.wokis.commands.sound

class SoundCommandHandler(
    private val actions: PlayerActionsPort,
    private val localizationService: GuildLocalizationService,
) : CommandHandler {

    override val name: String = "sound"

    override suspend fun handle(context: CommandContext, responder: CommandResponder) {
        // Every decision lives here; replies go through the responder.
    }
}
```

**5. Dependency Wiring (JdaBootstrap.kt)**

There is no DI container. `JdaBootstrap` is the composition root and constructs the handler
manually inside `buildCommands()`:

```kotlin
JdaSoundCommand(
    SoundCommandHandler(actions, localizationService, messagePort),
    localizationService,
)
```

**6. CRITICAL: registration and routing (JdaBootstrap.kt)**

**This is the MOST COMMONLY FORGOTTEN step!**

A command needs **four** wirings; missing any one means it never appears or never answers:

**a) Handler list (routing)**
```kotlin
buildCommandRouter(
    handlers = listOf(localeCommand, playCommand, controlCommand) + familyCommands + radioCommand,
    // ...
)
```
Routing is by `CommandHandler.name`; there is no `onExecute` switch to extend.

**b) Definition publication**
```kotlin
soundCommand.registerIn(registrar, guildId)
// or: registrar.register(guildId, definition)
```

**c) Autocomplete (`buildAutocompleteRouter`, if applicable)**
```kotlin
JdaAutocompleteRouter(listOf(LocaleAutocompleteHandler(), SoundAutocompleteHandler(soundsCatalog)))
```

**d) Components (`buildComponentRouter`, if applicable)**
```kotlin
SOUNDS_PAGINATION_IDS.map { id ->
    SoundPaginationHandler(id = id, soundsCatalog = soundsCatalog, viewFactory = soundsViewFactory)
}
```

**7. Update Tests (handler / adapter tests)**

Strict MockK only — no `relaxed = true`:

```kotlin
class JdaSoundCommandTest {
    private val actions = mockk<PlayerActionsPort>()
    private val localizationService = mockk<GuildLocalizationService>()
    private val responder = mockk<CommandResponder>()

    @Test
    fun `Given a sound invocation When handled Then defer publicly then reply`() = runTest {
        // Given
        coEvery { responder.defer(ephemeral = false) } just Runs
        coEvery { actions.play(any(), "boom") } returns "playing"

        // When
        JdaSoundCommand(SoundCommandHandler(actions, localizationService), localizationService)
            .handle(context, responder)

        // Then
        coVerify(exactly = 1) { responder.defer(ephemeral = false) }
        coVerify(exactly = 1) { responder.respond(any()) }
    }
}
```

**8. Create Command Tests**

Create comprehensive tests in `commands/src/test/kotlin/es/wokis/commands/<command>/`:

```kotlin
class SoundCommandTest {
    // Test: Command registration
    // Test: Command execution
    // Test: Autocomplete
    // Test: Error handling
}
```

#### Pattern: Separating Command Concerns

When you have similar functionality (like playing audio), consider separating concerns:

**Example: `/play` vs `/sound`**

- **`/play`** - External content (URLs, search, mixes)
  - YouTube URLs
  - Spotify links
  - Search queries ("never gonna give you up")
  - Mixes and playlists

- **`/sound`** - Local content only
  - Files from `./audio/` folder
  - Known sound names
  - Autocomplete support
  - Custom display names (no "Unknown Artist")

**Benefits:**
1. **Better UX**: Autocomplete for local sounds, direct input for URLs
2. **Clear separation**: `/play` for external, `/sound` for internal
3. **Easier maintenance**: Different logic for different sources
4. **Better error handling**: Different messages for "file not found" vs "search failed"

#### Critical Reminders

**Always verify CommandHandlerService has ALL registrations**
- Missing constructor parameter = compile error
- Missing `onRegisterSimpleCommand()` = command won't appear in Discord
- Missing `onExecute()` case = "Unknown command" error
- Missing `onAutocomplete()` = autocomplete won't work

**Test with real Discord server**
- Commands may appear in code but not in Discord if registration is incomplete
- Use Discord's "Refresh Commands" if testing locally

**Follow the pattern**
- Look at existing commands (PlayCommand, QueueCommand) as examples
- Copy the structure, change the details
- Consistency makes it easier for other monkes!

#### Troubleshooting

**Command doesn't appear in Discord**
- Check `onRegisterSimpleCommand()` has your command
- Verify CommandName matches command name exactly
- Check Discord permissions and bot token

**"Unknown command" error**
- Missing case in `onExecute()` switch statement
- Check CommandName spelling matches

**Autocomplete doesn't work**
- Missing `onAutoComplete()` implementation
- Missing case in `onAutocomplete()`
- Check `autocomplete = true` in argument definition

### Slash Commands

Three main types:

1. **Simple Command** (`SubCommand`):
```kotlin
class PlayCommand : SubCommand {
    override suspend fun onExecute(interaction, response) { }
}
```

2. **Group Command** (`GroupCommand`):
```kotlin
class RadioGroupCommand(...) : GroupCommand {
    override suspend fun onExecute(interaction, response) {
        // Route to appropriate subcommand based on interaction.command.name
    }
}
```

3. **Component Handler** (`Component`):
```kotlin
class RadioListCommand(...) : SubCommand, Component {
    override suspend fun onInteract(interaction) {
        // Handle button clicks
    }
}
```

## Embeds

### Creating Embeds

Basic embed structure:

```kotlin
response.respond {
    embed {
        title = "Title"
        description = "Description"
        color = Color(0x01B05B)  // Green
        
        field {
            name = "Field Name"
            value = "Field Value"
            inline = true  // For side-by-side columns
        }
        
        footer {
            text = "Footer text"
        }
    }
}
```

### Paginated Embeds

Use `createPaginatedEmbedMessage` utility for multi-page content:

```kotlin
response.respond {
    createPaginatedEmbedMessage(
        locale = locale,
        localizationService = localizationService,
        title = "Title",
        description = null,
        currentPage = 1,
        currentPageContent = pageContent,  // List<String> (columns)
        columns = 3,                       // Max 3 inline columns
        pageCount = totalPages,
        previousButtonCustomId = "prev_btn",
        nextButtonCustomId = "next_btn"
    )
}
```

### Column Layout

Discord supports maximum **3 inline fields per row**:

```kotlin
// Format data into columns
val itemsPerColumn = (items.size + columns - 1) / columns
val pageContent = items.chunked(itemsPerColumn).map { 
    it.joinToString("\n") 
}
```

### Embed Limitations

- **Fields**: Maximum 25 per embed
- **Field Name**: 256 characters
- **Field Value**: 1024 characters
- **Description**: 4096 characters
- **Title**: 256 characters

## Interactions

### Button Interactions

```kotlin
override suspend fun onInteract(interaction: ComponentInteraction) {
    val customId = (interaction as? ButtonInteraction)?.component?.customId
    
    when (customId) {
        "prev_btn" -> handlePrevious()
        "next_btn" -> handleNext()
    }
}
```

### Autocomplete

```kotlin
override suspend fun onAutocomplete(interaction: AutoCompleteInteraction) {
    val focusedOption = interaction.focusedOption
    val input = focusedOption.value
    
    // Suggest matching items
    interaction.suggest(radios.filter { it.contains(input, ignoreCase = true) })
}
```

### Message Components

Button creation in embeds:

```kotlin
components = mutableListOf(
    ActionRowBuilder().apply {
        interactionButton(
            style = ButtonStyle.Secondary,
            customId = "prev_btn"
        ) {
            label = localizationService.getString(LocalizationKeys.QUEUE_PREVIOUS_BUTTON_LABEL, locale)
            disabled = currentPage == 1
        }
    }
)
```

## Localization

Always localize user-facing content:

```kotlin
val locale = interaction.guildLocale.orDefaultLocale()

embed {
    title = localizationService.getString(
        key = LocalizationKeys.RADIO_LIST_EMBED_TITLE,
        locale = locale
    )
}
```

## Voice Channels

### Connecting

Voice lives behind `:core`'s `VoiceSessionPort`; the JDA implementation is
`JdaVoiceSessionPort` in `:jda-runtime`:

```kotlin
val audioManager = guild.audioManager
audioManager.setConnectionListener(waiter)   // awaits connected/disconnected
audioManager.setAutoReconnect(false)
audioManager.openAudioConnection(channel)
audioManager.setSendingHandler(JdaAudioSendHandler(source))
```

### Audio Playback

Uses Lavaplayer (via `:player`'s `PlayerEngine`) with JDA's `AudioSendHandler`:
- Pre-encoded Opus frames are pulled by the send handler
- Supports multiple sources (YouTube, SoundCloud, Spotify, Radio)
- Per-guild audio player instances

## Caching Strategy

### In-Memory Caching

For static data like country codes:

```kotlin
class RadioService {
    private var cachedCountryCodes: RadioCountryCodeDTO? = null
    private var cacheTimestamp: Long = 0
    private val CACHE_EXPIRATION_MS = 3600000L  // 1 hour
    
    suspend fun getCountryCodes(): RemoteResponse<RadioCountryCodeDTO> {
        val currentTime = System.currentTimeMillis()
        
        // Return cached data if valid
        if (cachedCountryCodes != null && (currentTime - cacheTimestamp) < CACHE_EXPIRATION_MS) {
            return RemoteResponse.Success(cachedCountryCodes!!)
        }
        
        // Fetch and cache
        return apiCall().also {
            cachedCountryCodes = it
            cacheTimestamp = currentTime
        }
    }
}
```

**Performance**: 75x faster (150ms API → 2ms cache)

## Error Handling

All Discord operations should handle errors gracefully:

```kotlin
when (val result = service.call()) {
    is RemoteResponse.Success -> { /* Handle success */ }
    is RemoteResponse.Error -> {
        response.respond {
            content = localizationService.getString(
                key = LocalizationKeys.ERROR_MESSAGE,
                locale = locale
            )
        }
    }
}
```

## Best Practices

1. **Always localize** user-facing strings
2. **Use constants** for custom IDs (ComponentsEnum)
3. **Handle errors** with user-friendly messages
4. **Cache static data** to reduce API calls
5. **Test interactions** with mocked Discord objects
6. **Follow rate limits** - Discord has strict rate limits
7. **Use embeds** for rich formatting (not plain text when possible)

## Testing

Neutral handlers are tested against `CommandContext` + a strict `CommandResponder` mock; JDA types
stay in `:jda-runtime` tests:

```kotlin
val context = CommandContext(
    commandName = "play",
    guildId = GuildId(1u),
    channelId = ChannelId(2u),
    userId = UserId(3u),
    locale = null,
)
val responder = mockk<CommandResponder>()   // strict: no relaxed = true
coEvery { responder.defer(ephemeral = false) } just Runs
```

See `testing.instructions.md` for full testing patterns.
