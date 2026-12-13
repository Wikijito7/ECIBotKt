# ECIBotKt - Copilot Instructions

## Project Overview

**ECIBotKt** is a Discord bot written in Kotlin (JVM application) that provides music playback, text-to-speech, internet radio, and custom sound features. It's a rewrite of the original Python ECIBot with improved architecture and type safety.

### Key Information
- **Language**: Kotlin 2.3.10
- **Build Tool**: Gradle with Kotlin DSL
- **JDK**: Java 21
- **Architecture**: Clean Architecture, manual constructor injection (no DI container)
- **Discord Library**: JDA 6.7.0 (isolated in `:jda-runtime`)

### Main Features
- **Music**: YouTube, SoundCloud, Spotify via Lavaplayer
- **TTS**: Text-to-speech with multiple voices (FloweryTTS)
- **Radio**: Internet radio stations with search and country filtering
- **Custom Sounds**: Upload and play custom sound clips
- **Queue Management**: Per-guild isolated queues
- **Multi-language**: English and Spanish support

## Technical Summary

### Architecture Patterns
- **Dependency Injection**: none — `JdaBootstrap` is the composition root and wires dependencies by hand
- **Command Pattern**: gateway-neutral `CommandHandler`s behind `CommandContext`/`CommandResponder`, routed by JDA adapters
- **Repository/Service Pattern**: Clear separation between data access and business logic
- **Clean Architecture**: Presentation → Application → Domain → Infrastructure layers

### Project Structure
```
core/                 # neutral domain, localization, message, voice, neutral commands
commands/             # gateway-neutral command handlers per command
player/               # Lavaplayer engine and message views
configuration/        # shared JSON configuration
locale-persistence/   # shared JSON locale persistence
jda-runtime/          # JDA adapters, JdaBootstrap, fat JAR
src/test/kotlin/architecture/   # root-project architecture tests
```

### Key Libraries
- **JDA**: Discord API wrapper (6.7.0)
- **Ktor**: HTTP client for API calls
- **Lavaplayer**: Audio playback and streaming
- **Kotlinx Serialization**: JSON serialization
- **Mockk**: Testing framework

### Special Configurations

#### Module Layout
- `:core`, `:configuration`, `:locale-persistence`, `:player`, `:commands` stay gateway-neutral
- `:jda-runtime` holds the JDA adapters, `JdaBootstrap` and the fat JAR (`:jda-runtime:fatJar`)
- All dependencies resolve from public Maven repositories — no local JARs

#### In-Memory Caching
Country codes are cached for 1 hour to reduce API calls:
- 75x performance improvement (150ms → 2ms)
- Cache clears on bot restart
- See `discord-integration.instructions.md` for implementation

### Code Quality
- **Detekt**: Strict static analysis and code style enforcement (formatting ruleset included)
- **Jacoco**: Code coverage reporting
- **SonarCloud**: Quality gates in CI/CD
- All code must pass Detekt checks before merge

### Testing Strategy
- **Framework**: Kotlin Test with Mockk
- **Pattern**: Mock external dependencies (Discord API, HTTP clients)
- **Coverage**: See the current Gradle test reports (`build/reports/tests/`) rather than a fixed count
- **CI**: Tests run on every PR via GitHub Actions

## Working with This Project

### Before Starting
1. Read `.memory/STATUS.md` for current project state
2. Check `.github/instructions/` for topic-specific guidance
3. Verify Java 21 is installed
4. Ensure Discord bot token is configured

### Common Tasks
- **Build**: `./gradlew build`
- **Test**: `./gradlew test`
- **Detekt**: `./gradlew detektBudget`
- **Coverage**: `./gradlew jacocoTestReport`

### Adding New Features
1. Follow clean architecture patterns
2. Use constructor injection; `JdaBootstrap` is the composition root (no DI container)
3. Add localization keys for all user-facing strings
4. Write tests for new functionality
5. Ensure Detekt compliance

## Related Documentation

- **Architecture**: `.github/instructions/architecture.instructions.md`
- **Dependencies**: `.github/instructions/dependencies.instructions.md`
- **Discord Integration**: `.github/instructions/discord-integration.instructions.md`
- **Testing**: `.github/instructions/testing.instructions.md`
- **Localization**: `.github/instructions/localization.instructions.md`
- **Code Style**: `.github/instructions/code-style.instructions.md`

## Important Notes

- **NOT an Android project** - This is a JVM console application despite being in AndroidStudioProjects directory
- Uses JDA 6.7.0 inside `:jda-runtime`; no Kord, no local JARs
- Audio features require voice channel permissions
- Guild-specific state is isolated by guild ID
- Configuration via JSON files in `src/main/resources/`
