# Dependencies Instructions

## Dependency Management

This project uses **Gradle with Kotlin DSL** for dependency management.

## Version Catalog

Dependencies are defined in `gradle/libs.versions.toml`:

```toml
[versions]
kotlin = "2.3.10"
jda = "6.7.0"
ktor = "3.1.3"
mockk = "1.14.2"

[libraries]
ktor-client-core = { module = "io.ktor:ktor-client-core", version.ref = "ktor" }
jda = { module = "net.dv8tion:JDA", version.ref = "jda" }
mockk = { module = "io.mockk:mockk", version.ref = "mockk" }

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
```

### Usage in build.gradle.kts
```kotlin
dependencies {
    implementation(libs.jda)
    implementation(libs.ktor.client.core)
}
```

All dependencies resolve from public Maven repositories (`mavenCentral`, `maven.lavalink.dev`,
`maven.topi.wtf`). There are no local JARs and no `flatDir` repository.

## Key Dependencies

### Discord Integration
- **JDA** (`net.dv8tion:JDA`, 6.7.0): Discord API wrapper
- **libdave** (API `0.2.0` / natives `0.2.0`, plus `adapter-jda`): DAVE voice encryption
- Only `:jda-runtime` depends on JDA; every other module stays gateway-neutral

### HTTP & Networking
- **Ktor**: HTTP client framework
  - Client core, CIO engine, logging
  - Content negotiation, JSON serialization
  - OkHttp engine

### Audio Processing
- **Lavaplayer**: Audio playback (2.2.7)
- **Lavaplayer-youtube**: YouTube support
- **Lavaplayer-lavasrc**: Additional sources (Spotify, Deezer)

### Serialization
- **Kotlinx Serialization**: JSON (1.8.1)

### Testing
- **Mockk**: Mocking framework (1.14.2)
- **Kotlinx Coroutines Test**: Coroutine testing
- **JUnit Jupiter**: Test framework

### Logging
- **SLF4J Simple**: Logging implementation

## Build Commands

```bash
# Refresh dependencies
./gradlew --refresh-dependencies

# Check dependency tree
./gradlew dependencies

# Build project
./gradlew build

# Create the runnable fat JAR (single artifact for the JDA runtime)
./gradlew :jda-runtime:fatJar
```

## Troubleshooting

### Missing transitive dependency
```
java.lang.NoClassDefFoundError: kotlinx/datetime/Instant
```
**Fix**: Add the missing dependency to the owning module's `build.gradle.kts`

### Class not found at runtime
```
java.lang.ClassNotFoundException: io.ktor.client.engine.okhttp.OkHttp
```
**Fix**: Add ktor-client-okhttp dependency

### Version conflicts
Check dependency tree:
```bash
./gradlew dependencies --configuration runtimeClasspath
```

## Best Practices

1. **Use version catalog** for all dependencies
2. **Declare dependencies in the module that uses them**, not in the root aggregator
3. **Test after dependency changes** - run the full test suite
4. **Update regularly** - check for new stable versions
5. **Pin versions** - avoid using `+` or dynamic versions
