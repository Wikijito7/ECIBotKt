---
name: localization
description: "CRITICAL: Load when adding or changing any user-facing string, command description, embed text or button label. Canonical source is lang.yml + *MessageKeys in :core. A raw literal or a missing Spanish key ships an untranslated bot."
---

## When to use me
- Adding any user-facing text (command reply, embed, footer, button label, error).
- Adding or renaming a command description or option description.
- Debugging "Key not found", a missing translation, or English text in a Spanish guild.
- Adding a new language file.

## Not intended for
- Registering the command that uses the key → use `discord-integration`
- Test fixtures for localized strings → use `testing`
- Build gates → use `quality-check`

---

## How the catalog works

Two layers, both in `:core`:

1. **YAML catalog** — `core/src/main/resources/lang/`
   - `lang.yml` is the default (`en-US`) and the fallback for every key.
   - `lang_<tag>.yml` holds each translation (`lang_es-ES.yml` today).
2. **Typed key objects** — `core/src/main/kotlin/es/wokis/localization/`
   - `CommandMessageKeys.kt`, `LocaleMessageKeys.kt`, `PlayerMessageKeys.kt`,
     `RadioMessageKeys.kt`, `RadioPaginationMessageKeys.kt`.
   - There is **no** `LocalizationKeys` monolith. Add each constant to the object that owns the
     feature area.

Strings resolve **per key**: a supported locale without a translation file (or without that key)
falls back to the English value instead of hiding the message. A key absent everywhere throws
`NoLocalizationFoundException`.

## Key-value format

```yaml
play_command_description: Plays given content with that name or url
play_command_input_description: Content to play, separated by a blank space
now_playing: 🎶 Playing %s in %s
queue_embed_title: Sound queue
paginated_embed_footer: Page %d of %d
```

These lines live in `core/src/main/resources/lang/lang.yml`; the Spanish file mirrors them.

Keys are lowercase snake_case and must exist in `lang.yml` **and** every translation file.

## Add a new string

### Step 1 — add the YAML entry

In `lang.yml`:

```yaml
my_new_key: This is the English text
```

In `lang_es-ES.yml`:

```yaml
my_new_key: Este es el texto en español
```

### Step 2 — add the key constant

```kotlin
object PlayerMessageKeys {
    const val MY_NEW_KEY = "my_new_key"
    const val QUEUE_EMBED_FOOTER = "paginated_embed_footer"
}
```

### Step 3 — use it through `GuildLocalizationService`

```kotlin
import es.wokis.localization.PlayerMessageKeys

// Simple text; the adapter supplies the guild identity and guild default locale
val text = localizationService.getString(
    key = PlayerMessageKeys.MY_NEW_KEY,
    guildId = guildId,
    guildDefaultLocale = guildDefaultLocale,
)

// Formatted text
val formatted = localizationService.getStringFormat(
    PlayerMessageKeys.QUEUE_EMBED_FOOTER,
    guildId,
    guildDefaultLocale,
    currentPage,
    totalPages,
)
```

Inside a neutral handler, prefer the `message` / `respondLocalized` helpers in
`commands/src/main/kotlin/es/wokis/commands/player/PlayerCommandSupport.kt`; they take the
`CommandContext` and apply `context.guildId` plus `context.guildLocale`.

### Step 4 — localize the command metadata

```kotlin
val description = localizationService.getDefaultString(PlayerMessageKeys.PLAY_COMMAND_DESCRIPTION)
descriptionLocalizations = localizationService.getLocalizations(
    PlayerMessageKeys.PLAY_COMMAND_DESCRIPTION,
)
```

`getDefaultString` is the `en-US` value used as the published description;
`getLocalizations` is the per-locale map Discord receives.

## `GuildLocalizationService` API

Gateway-neutral service in `:core` (`es.wokis.localization.GuildLocalizationService`).

| Method | Use for |
|--------|---------|
| `getString(key, guildId, guildDefaultLocale)` | Text without formatting |
| `getStringFormat(key, guildId, guildDefaultLocale, vararg arguments)` | Text with `%s` / `%d` placeholders |
| `getLocalizations(key)` | All language variants for the gateway |
| `getDefaultString(key)` | The `en-US` value |

All methods are `suspend` except `getLocalizations`/`getDefaultString`.

## Locale resolution order

1. The guild's persisted locale from `:locale-persistence` (when it is a canonical tag).
2. The adapter-supplied guild default locale.
3. `en-US`.

A user/client locale is never persisted as the guild default. Adapters map their gateway locale to
the canonical `LocaleCode` tag from `DiscordLocaleCatalog`; there is no
`interaction.guildLocale.orDefaultLocale()` extension to call.

## Formatting placeholders

```yaml
my_key: Hello %s, you have %d messages
queue_description: Currently there are %d sounds in the queue of %s
embed_footer: Page %d of %d
```

```kotlin
localizationService.getStringFormat(
    PlayerMessageKeys.MY_NEW_KEY,
    guildId,
    guildDefaultLocale,
    "User",
    5,
)
// "Hello User, you have 5 messages"
```

`getStringFormat` calls `String.format`, so argument order and count must match the placeholder
order in both YAML files.

## Best practices

1. **Always update both files** — `lang.yml` and `lang_es-ES.yml`; never ship one alone.
2. **Use descriptive keys** — `radio_play_found`, never `message_1`.
3. **Group related keys** — add to the matching `*MessageKeys` object, not a catch-all.
4. **Reuse keys** instead of duplicating near-identical strings.
5. **Declare the constant** in the object and use it; no raw key literals in handlers.
6. **Pass `guildId` + `guildDefaultLocale`** from the neutral context; never pass a user locale.
7. **Check the default too** — a missing `lang.yml` entry throws at runtime.

## Common key areas

Command descriptions:

```yaml
play_command_description: Plays given content with that name or url
queue_command_description: Shows the current queue
radio_command_description: Manage radio stations
```

Errors:

```yaml
error_no_voice_channel: You need to be in a voice channel
error_no_guild: You need to be in a guild
error_no_content_provided: %s is required. You need to provide this field
```

Success and status:

```yaml
added_track_to_queue: Added %s to the queue
now_playing: 🎶 Playing %s in %s
```

UI labels:

```yaml
paginated_embed_previous_button_label: Previous
paginated_embed_next_button_label: Next
player_pause: Pause
player_resume: Resume
```

These are separate snippets only for readability — the real files are one contiguous block with no
comments and no blank lines.

## Adding a new language

1. Create `core/src/main/resources/lang/lang_<tag>.yml` using a canonical Discord tag (for example
   `lang_fr.yml`, `lang_pt-BR.yml`).
2. Copy every key from `lang.yml` and translate the values.
3. Add the tag to `DiscordLocaleCatalog.supportedLocales` in
   `core/src/main/kotlin/es/wokis/domain/locale/DiscordLocaleCatalog.kt`. Only canonical tags there
   can be selected or persisted; the catalog itself auto-discovers the YAML file.
4. Verify the strings render with a client in that language; missing keys fall back to English.

## YAML notes

The catalog is parsed line by line (`key: value`, split on the first `": "`), not by a YAML
library:

- One `key: value` per line, with a single space after the colon.
- **No blank lines and no `#` comments** — a line without `": "` fails the load.
- **No multiline scalars** (`|`, `>`): the loader would treat them as ordinary text.
- Use `\n` inside a value for a line break; the loader converts it.
- Keys use underscores: `my_key_name`.
- Values may contain emoji, `%s`/`%d` and Discord markdown.
- IDE warnings about special characters are expected and do not affect runtime.

## Troubleshooting

| Symptom | Fix |
|---------|-----|
| `NoLocalizationFoundException: <key>` | Add the key to `lang.yml` (and the Spanish file) |
| English text in a Spanish guild | Missing key in `lang_es-ES.yml`, or the guild locale is not canonical |
| `IllegalFormatException` | Placeholder count/order differs between locales |
| New language ignored | Tag missing from `DiscordLocaleCatalog.supportedLocales`, or the file is not under `lang/` |
| Command description not translated | `descriptionLocalizations` not set from `getLocalizations(key)` |

## References

- Catalog: `core/src/main/resources/lang/*.yml`
- Key objects: `core/src/main/kotlin/es/wokis/localization/*MessageKeys.kt`
- Service: `core/src/main/kotlin/es/wokis/localization/GuildLocalizationService.kt`
- Catalog loader: `core/src/main/kotlin/es/wokis/localization/LocalizationCatalog.kt`
- Locale tags: `core/src/main/kotlin/es/wokis/domain/locale/DiscordLocaleCatalog.kt`
