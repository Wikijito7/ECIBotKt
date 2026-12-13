---
name: code-quality
description: "CRITICAL: Load when a Detekt finding blocks the build, or before refactoring a handler, view or service. Covers the formatting ruleset (ktlint-backed), the repository-wide 40-finding gate, and the approved refactoring patterns for this codebase. Guessing at code style means a red gate, a suppression that will be rejected, or a refactor that breaks the use-case contracts."
---

## When to use me
- `./gradlew detektBudget` reports a finding you need to clear.
- You are about to refactor duplicated handlers, conditionals or magic values.
- You are adding a new file, or reformatting an existing one.
- You need to know which style rules are deliberately disabled here.
- You are reviewing whether a change is quality-gate clean before handing it off.

## Not intended for
- Running the full pre-PR gate and reporting evidence → `quality-check`.
- Module boundaries, ports and wiring → `architecture`.
- `lang.yml` keys and translations → `localization`.
- Writing or repairing tests → `testing`.
- Library choices and versions → `dependencies`.

---

## Toolchain

There is no standalone ktlint plugin, task or workflow. Formatting is enforced by Detekt through the
`detekt-formatting` ruleset, which wraps the ktlint rules. Consequences:

- `./gradlew detektBudget` is the only gate; there is no `ktlintCheck` to run.
- `config/detekt/detekt.yml` is the rule configuration; `.editorconfig` still informs the wrapped
  ktlint rules.
- `autoCorrect = false`, so the build reports and never rewrites. Fix by hand or with the IDE.
- Findings are counted repository-wide (limit 40) across the root project and every
  Detekt-enabled module; `maxIssues = 40` per project is not the real ceiling.

Disabled in `.editorconfig` on purpose: wildcard imports, trailing commas, function-signature and
class-signature rules, multiline-expression wrapping, experimental rules. Do not "fix" code toward a
rule that is disabled.

## Common formatting findings

| Rule | Fix |
|------|-----|
| `import-ordering` | Sort imports alphabetically; no blank-line grouping games |
| `final-newline` | Every file ends with exactly one newline |
| `blank-line-between-when-conditions` | Blank line between multiline `when` branches |
| `no-trailing-spaces` | No spaces at end of any line, including blank lines |
| `no-empty-first-line-in-method-block` | No blank line as the first line of a body |
| `no-blank-line-before-rbrace` | No blank line before a closing brace |
| `comment-wrapping` | Put block comments on their own lines |

```kotlin
// Wrong: unsorted imports, trailing spaces, blank line before the brace
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import net.dv8tion.jda.api.entities.Guild

fun play() {

    load()
}

// Correct
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel

fun play() {
    load()
}
```

The full style reference for this repository is the Detekt configuration plus the EditorConfig
above; both live in the repo and win over habit.

## Refactoring patterns

### 1. Collapse duplication with a default parameter

```kotlin
// Before: two loaders, two near-identical result handlers
fun loadAndPlay(url: String) = manager.loadItem(url, handlerFor(url, addToFront = false))
fun loadAndPlayNext(url: String) = manager.loadItem(url, handlerFor(url, addToFront = true))

// After: one entry point, one handler factory
fun loadAndPlay(url: String, addToFront: Boolean = false) =
    manager.loadItem(url, handlerFor(url, addToFront))
```

Default parameters keep call sites source compatible, which is why they beat overloads here.

### 2. Prioritized search: exact, then contains

```kotlin
fun findTrack(searchTerm: String): Track? {
    val normalized = searchTerm.lowercase()
    val exact = queue.indexOfFirst { it.displayName.lowercase() == normalized }
    val index = if (exact != NOT_FOUND) {
        exact
    } else {
        queue.indexOfFirst { it.displayName.lowercase().contains(normalized) }
    }
    return queue.getOrNull(index)
}
```

### 3. Autocomplete ordering, 25 suggestions

Autocomplete is gateway neutral: implement `AutocompleteHandler` and answer through
`AutocompleteResponder`. Ordering is prefix matches first, then substring matches, each sorted, then
truncated. Every suggestion is used as both label and value.

```kotlin
private const val MAX_SUGGESTIONS = 25
private const val MAX_CHOICE_LENGTH = 100

class SoundAutocompleteHandler(
    private val soundsCatalog: SoundsCatalogPort,
) : AutocompleteHandler {

    override val commandName: String = PlayerCommandDefinitions.SOUND_COMMAND_NAME

    override val optionName: String = PlayerCommandDefinitions.SOUND_OPTION_NAME

    override suspend fun handle(context: AutocompleteContext, responder: AutocompleteResponder) {
        if (context.input.isEmpty()) {
            responder.respond(emptyList())
            return
        }
        val names = soundsCatalog.soundNames()
        val prefixMatches = names
            .filter { name -> name.startsWith(context.input, ignoreCase = true) }
            .sortedBy { name -> name.lowercase() }
        val substringMatches = names
            .filter { name ->
                !name.startsWith(context.input, ignoreCase = true) &&
                    name.contains(context.input, ignoreCase = true)
            }
            .sortedBy { name -> name.lowercase() }
        responder.respond(
            (prefixMatches + substringMatches)
                .take(MAX_SUGGESTIONS)
                .map { name -> name.take(MAX_CHOICE_LENGTH) },
        )
    }
}
```

Never import an interaction type into the handler; the adapter maps `context.input` from the focused
option and turns the list into choices.

### 4. Extract constants

```kotlin
private const val PROTOCOL_SEPARATOR = "://"
private const val DEFAULT_PROTOCOL = "https://"
private const val NOT_FOUND = -1

val separator = url.indexOf(PROTOCOL_SEPARATOR)
val protocol = if (separator != NOT_FOUND) url.take(separator + PROTOCOL_SEPARATOR.length) else DEFAULT_PROTOCOL
```

No magic numbers, no repeated literals, and the constant name carries the meaning.

### 5. Expression body for single-return functions

```kotlin
// Before
fun String.toStreamUrl(): String {
    return UrlTransformer.transform(this)
}

// After
fun String.toStreamUrl(): String = UrlTransformer.transform(this)
```

### 6. Signature changes propagate

Changing a method signature invalidates every caller and every test double. Update the implementation
and its call sites here; mocks and verifications (`justRun`, `coEvery`, `coVerify`) belong to the
test-owner agent. Never edit test sources to make a refactor compile.

## Anti-patterns

1. Boolean trap: `fun process(data: Data, flag1: Boolean, flag2: Boolean)` — use an enum or two
   named functions.
2. Over-generalization: a private helper that serves one call site with five parameters.
3. Breaking changes without defaults: add a defaulted parameter instead of a new overload.
4. Suppression as a fix: no `@Suppress`, baseline entry, source exclusion or raised budget to clear
   a finding.
5. Long bodies with nested `when`: extract the branch that has a name.

## Quality checklist

- [ ] `./gradlew detektBudget` passes and the finding count did not grow
- [ ] Findings fixed, not suppressed, baselined or excluded
- [ ] No trailing spaces, exactly one final newline
- [ ] Imports sorted, no wildcard imports added
- [ ] Duplication collapsed with a default parameter where the bodies matched
- [ ] Constants extracted; no magic strings or numbers
- [ ] Expression body used where the function is a single return
- [ ] Gateway-neutral contracts preserved (no interaction types in handlers)
- [ ] Call sites of a changed signature updated; test updates handed off

## References
- `quality-check` — the full pre-PR gate and evidence rules
- `architecture` — where a refactor is allowed to live
- `testing` — test doubles for changed signatures
- `config/detekt/detekt.yml`, `.editorconfig`, `build.gradle.kts`
- Detekt configuration docs: https://detekt.dev/docs/introduction/configurations
- ktlint rules used by the formatting ruleset: https://pinterest.github.io/ktlint/
- Kotlin coding conventions: https://kotlinlang.org/docs/coding-conventions.html
