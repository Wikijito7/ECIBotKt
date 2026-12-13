# Localization Instructions

## Overview

ECIBotKt supports multiple languages (English and Spanish) using a YAML catalog in `:core` plus typed key objects.

## How It Works

### 1. YAML Files

Language files located in `core/src/main/resources/lang/`:

```
lang/
├── lang.yml           # Default (English)
└── lang_es-ES.yml     # Spanish
```

### 2. Key-Value Format

```yaml
# lang.yml
play_command_description: Play the sound with that name or the given url
play_command_input_description: Sounds to play separated by a space
now_playing: 🎶 Now playing %s on %s
queue_embed_title: Sound queue
queue_embed_footer: Page %d of %d
```

### 3. Typed Key Objects

Key constants live next to the catalog in `:core`, one object per area:

```
core/src/main/kotlin/es/wokis/localization/
├── CommandMessageKeys.kt
├── LocaleMessageKeys.kt
├── PlayerMessageKeys.kt
├── RadioMessageKeys.kt
└── RadioPaginationMessageKeys.kt
```

Add a `const val` to the matching object when you introduce a key:

```kotlin
object PlayerMessageKeys {
    const val MY_NEW_KEY = "my_new_key"
    const val QUEUE_EMBED_FOOTER = "queue_embed_footer"
}
```

## Adding New Strings

### Step 1: Add to YAML

Add to both `lang.yml` and `lang_es-ES.yml`:

```yaml
# lang.yml
my_new_key: This is the English text

# lang_es-ES.yml
my_new_key: Este es el texto en español
```

### Step 2: Add the Key Constant

Add the constant to the matching object in `core/src/main/kotlin/es/wokis/localization/`:

```kotlin
object PlayerMessageKeys {
    const val MY_NEW_KEY = "my_new_key"
}
```

### Step 3: Use in Code

```kotlin
import es.wokis.localization.PlayerMessageKeys

// Simple string; the adapter supplies the guild identity and default locale
val text = localizationService.getString(
    key = PlayerMessageKeys.PLAYER_TITLE,
    guildId = guildId,
    guildDefaultLocale = guildDefaultLocale,
)

// Formatted string with arguments
val formatted = localizationService.getStringFormat(
    PlayerMessageKeys.QUEUE_EMBED_FOOTER,
    guildId,
    guildDefaultLocale,
    currentPage,
    totalPages,
)
```

### Step 4: Localize Command Descriptions

```kotlin
val description = localizationService.getString(
    PlayerMessageKeys.PLAY_COMMAND_DESCRIPTION,
    guildId,
    guildDefaultLocale,
)
descriptionLocalizations = localizationService.getLocalizations(
    PlayerMessageKeys.PLAY_COMMAND_DESCRIPTION
)
```

## LocalizationService

Gateway-neutral service in `:core` (`es.wokis.localization.GuildLocalizationService`).

### Methods

| Method | Use For |
|--------|---------|
| `getString(key, guildId, guildDefaultLocale)` | Simple text without formatting |
| `getStringFormat(key, guildId, guildDefaultLocale, vararg arguments)` | Text with placeholders (%s, %d) |
| `getLocalizations(key)` | All language variants for Discord |

### Locale Resolution

A guild's persisted locale wins, then the adapter-supplied guild default locale, then `en-US`.
Adapters resolve the guild default from the gateway; there is no client/guild-locale extension to call.

## Formatting Placeholders

### String Format
```yaml
my_key: Hello %s, you have %d messages
```

```kotlin
localizationService.getStringFormat(
    PlayerMessageKeys.MY_NEW_KEY,
    guildId,
    guildDefaultLocale,
    "User",
    5,
)
// Result: "Hello User, you have 5 messages"
```

### Multiple Placeholders
```yaml
embed_footer: Page %d of %d
queue_description: Currently there are %d sounds in the queue of %s
```

## Best Practices

1. **Always add to both language files** - Keep English and Spanish in sync
2. **Use descriptive keys** - `radio_play_found` better than `message_1`
3. **Group related keys** - Keep radio commands together
4. **Reuse keys when possible** - Don't duplicate similar strings
5. **Add the key constant** - Declare it in the matching `*MessageKeys` object in `:core`
6. **Test both languages** - Verify text displays correctly

## Common Keys

### Command Descriptions
```yaml
play_command_description: Play the sound with that name or the given url
queue_command_description: Shows the current queue
radio_command_description: Manage radio stations
```

### Error Messages
```yaml
error_no_voice_channel: You need to be connected to a voice channel
error_no_guild: You need to be in a server
```

### Success Messages
```yaml
added_track_to_queue: Added %s to the queue
now_playing: 🎶 Now playing %s on %s
```

### UI Labels
```yaml
queue_previous_button_label: Previous
queue_next_button_label: Next
player_pause: Pause
player_resume: Resume
```

## YAML Syntax Notes

- Keys use underscores: `my_key_name`
- Values can use special characters
- Multiline strings use `|` or `>` (not recommended for localization)
- Escape special Discord markdown if needed

## Troubleshooting

### Key not found
```
Exception: Key 'my_key' not found
```
**Fix**: Add the key to `core/src/main/resources/lang/lang.yml` and both locale files

### Missing translation
**Fix**: Add key to both `lang.yml` and `lang_es-ES.yml`

### LSP errors in YAML
These are expected due to special characters in localization strings - they don't affect runtime.

## Adding New Languages

1. Create new file: `lang_xx-XX.yml` (e.g., `lang_fr-FR.yml`)
2. Copy all keys from `lang.yml`
3. Translate values
4. Update `LocalizationService` to support new locale
5. Test with Discord client in that language

## References

- Catalog: `core/src/main/resources/lang/*.yml`
- Key objects: `core/src/main/kotlin/es/wokis/localization/*MessageKeys.kt`
- Service: `core/src/main/kotlin/es/wokis/localization/GuildLocalizationService.kt`
