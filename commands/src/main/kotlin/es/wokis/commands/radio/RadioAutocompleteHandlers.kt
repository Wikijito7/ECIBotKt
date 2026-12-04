package es.wokis.commands.radio

import es.wokis.commands.neutral.AutocompleteContext
import es.wokis.commands.neutral.AutocompleteHandler
import es.wokis.commands.neutral.AutocompleteResponder
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_SUGGESTIONS = 25
private const val MAX_CHOICE_LENGTH = 100

/** The gateway only waits 3s for autocomplete, so the catalog lookup must never spend it all. */
private const val AUTOCOMPLETE_LOOKUP_TIMEOUT_MILLIS = 1_500L

/**
 * Neutral `/radio play` autocomplete: name matches from the catalog, mirroring Kord's
 * `RadioPlayCommand.onAutoComplete`. Kord truncates each choice with `takeAtMost(100)`.
 */
class RadioPlayAutocompleteHandler(
    private val catalog: RadioCatalogPort,
) : AutocompleteHandler {

    override val commandName: String = RadioCommandDefinitions.RADIO_COMMAND_NAME

    override val optionName: String = RadioCommandDefinitions.PLAY_OPTION_NAME

    override suspend fun handle(context: AutocompleteContext, responder: AutocompleteResponder) {
        if (context.input.isEmpty()) {
            responder.respond(emptyList())
            return
        }
        val stations = withTimeoutOrNull(AUTOCOMPLETE_LOOKUP_TIMEOUT_MILLIS) {
            catalog.searchStations(context.input)
                .take(MAX_SUGGESTIONS)
                .map { station -> station.name.takeAtMost(MAX_CHOICE_LENGTH) }
        }.orEmpty()
        responder.respond(stations)
    }
}

/**
 * Neutral `/radio search countrycode` autocomplete: country codes containing the typed text,
 * mirroring Kord's `RadioSearchCountryCodeCommand.onAutoComplete`.
 */
class RadioCountryCodeAutocompleteHandler(
    private val catalog: RadioCatalogPort,
) : AutocompleteHandler {

    override val commandName: String = RadioCommandDefinitions.RADIO_COMMAND_NAME

    override val optionName: String = RadioCommandDefinitions.SEARCH_COUNTRY_CODE_OPTION_NAME

    override suspend fun handle(context: AutocompleteContext, responder: AutocompleteResponder) {
        if (context.input.isEmpty()) {
            responder.respond(emptyList())
            return
        }
        val countryCodes = withTimeoutOrNull(AUTOCOMPLETE_LOOKUP_TIMEOUT_MILLIS) {
            catalog.countryCodes()
                .orEmpty()
                .filter { code -> code.contains(context.input, ignoreCase = true) }
                .take(MAX_SUGGESTIONS)
        }.orEmpty()
        responder.respond(countryCodes)
    }
}
