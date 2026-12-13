# Architecture Instructions

## Project Architecture

ECIBotKt follows **Clean Architecture** with clear separation of concerns across four layers:

```
Presentation Layer (Discord Commands)
    ↓
Application Layer (Services & Use Cases)
    ↓
Domain Layer (DTOs & Business Objects)
    ↓
Infrastructure Layer (Discord API, HTTP, DI)
```

## Layer Responsibilities

### 1. Presentation Layer (`commands/`)
- **Purpose**: Handle Discord interactions (slash commands, buttons, autocomplete)
- **Pattern**: Command Pattern with interfaces
- **Key Components**:
  - `Command`: Main command interface
  - `SubCommand`: Individual subcommands
  - `GroupCommand`: Commands with nested subcommands
  - `Component`: Interactive components (buttons)
  - `Autocomplete`: Autocomplete handlers

**Example Structure**:
```kotlin
class RadioGroupCommand(...) : GroupCommand, Component, Autocomplete {
    override suspend fun onRegisterCommand(...) { }
    override suspend fun onExecute(...) { }
    override suspend fun onInteract(...) { }
    override suspend fun onAutocomplete(...) { }
}
```

### 2. Application Layer (`services/`)
- **Purpose**: Business logic and orchestration
- **Pattern**: Service classes with single responsibility
- **Key Services**:
  - `GuildLavaPlayerService`: Audio playback per guild
  - `GuildQueueService`: Queue management per guild
  - `LocalizationService`: Multi-language support
  - `RadioService`: Radio station operations
  - `ConfigService`: Configuration management

**Service Pattern**:
```kotlin
class RadioService(
    private val httpClient: HttpClient,
    private val configService: ConfigService
) {
    suspend fun getCountryCodes(): RemoteResponse<RadioCountryCodeDTO> { }
}
```

### 3. Domain Layer (`data/`, `domain/`)
- **Purpose**: Data structures and business objects
- **Contents**:
  - DTOs for API responses
  - Business objects (TrackBO, etc.)
  - Error types and response wrappers

**Example DTO**:
```kotlin
@Serializable
@JsonIgnoreUnknownKeys
data class RadioDTO(
    @SerialName("radioName")
    val radioName: String,
    val url: String
)
```

### 4. Infrastructure Layer (`:jda-runtime`)
- **Purpose**: Discord gateway integration, HTTP, wiring
- **Components**:
  - `JdaBootstrap.kt`: Discord connection, event routing and composition root
  - `command/`, `player/`, `radio/`, `message/`, `voice/`: JDA adapters over the neutral modules
  - HTTP clients, logging, extensions

## Dependency Wiring

There is no DI container. `jda-runtime`'s `JdaBootstrap.kt` is the composition root and constructs
the shared services from `:core`, `:configuration`, `:locale-persistence`, `:player` and `:commands`
explicitly, then hands them to the handlers.

### Best Practices
- Use constructor injection
- Define interfaces for testability
- Keep construction in the composition root, not in handlers
- Share stateful services (player engine, localization) across handlers

## Key Patterns

### 1. Guild Isolation
Each Discord server (guild) has isolated state:
```kotlin
class GuildQueueService {
    private val guildPlayers = mutableMapOf<Snowflake, GuildLavaPlayerService>()
    
    fun getOrCreateLavaPlayerService(interaction): GuildLavaPlayerService {
        return guildPlayers.getOrPut(interaction.guildId) { ... }
    }
}
```

### 2. RemoteResponse Wrapper
All service methods return `RemoteResponse<T>`:
```kotlin
sealed class RemoteResponse<out T> {
    data class Success<T>(val data: T) : RemoteResponse<T>()
    data class Error<T>(val error: ErrorType) : RemoteResponse<T>()
}
```

### 3. Localization
All user-facing strings use localization:
```kotlin
localizationService.getString(
    key = LocalizationKeys.RADIO_PLAY_FOUND,
    locale = interaction.guildLocale.orDefaultLocale()
)
```

## Project Structure

```
ECIBotKt/
├── core/                # Neutral domain, command contracts, message views, localization catalog
│   └── src/main/kotlin/es/wokis/
├── configuration/       # Shared JSON configuration (`config.json` contract, template, loader)
├── locale-persistence/  # Persisted guild locale storage
├── player/              # Real-player engine shared by the adapters
├── commands/            # Gateway-neutral command handlers
├── jda-runtime/         # Runnable JDA adapter (bootstrap, router, gateway wiring)
│   └── src/main/kotlin/es/wokis/jda/
└── build.gradle.kts     # Aggregator: Detekt budget, Sonar and coverage aggregation
```

## State Management

### Per-Guild State
- Stored in memory (maps with guild ID as key)
- Cleared on bot restart
- Examples: Player state, queue, current track

### Configuration
- Shared `./data/config.json`, loaded at startup through `:configuration` (`ConfigLoader`)
- Template shipped in `configuration/src/main/resources/template/config_template.json`
- Environment-specific (debug vs production)

## Extension Functions

Add functionality to existing classes:
```kotlin
// Extension on Discord types
fun ChatInputCommandInteraction.getGuildId(): Snowflake = ...

// Extension on business objects
fun TrackBO.getDisplayTrackName(): String = ...
```

## Critical Rules

1. **Never mix layers**: Presentation code shouldn't access infrastructure directly
2. **Use constructor injection**: dependencies are passed into handlers, never created inside them;
   only the `JdaBootstrap` composition root constructs them (there is no DI container)
3. **Handle errors**: Always use RemoteResponse wrapper for service calls
4. **Localize everything**: User-facing strings must use localization
5. **Test services**: Business logic must have unit tests
