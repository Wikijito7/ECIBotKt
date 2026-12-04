package es.wokis.jda.player

import es.wokis.commands.radio.RadioCommandDefinitions
import es.wokis.commands.radio.RadioCommandHandler
import es.wokis.commands.radio.RadioPageSet
import es.wokis.localization.GuildLocalizationService
import es.wokis.message.ComponentId

/**
 * `/radio`; Kord parity: a group command with four subcommands (play, list, countrycodes, random)
 * and one search subcommand group (name, countrycode).
 *
 * The adapter only publishes the definition and defers the public reply; [RadioCommandHandler]
 * routes the subcommand segments the context mapper carries.
 */
internal class JdaRadioCommand(
    handler: RadioCommandHandler,
    localizationService: GuildLocalizationService,
) : JdaNeutralPlayerCommand(handler, RadioCommandDefinitions.radio(localizationService))

/** Component-id pairs the radio component router must handle. */
internal val RADIO_LIST_PAGINATION_IDS: List<ComponentId> = RadioPageSet.LIST.paginationIds

internal val RADIO_SEARCH_NAME_PAGINATION_IDS: List<ComponentId> = RadioPageSet.SEARCH_NAME.paginationIds

internal val RADIO_SEARCH_COUNTRY_CODE_PAGINATION_IDS: List<ComponentId> =
    RadioPageSet.SEARCH_COUNTRY_CODE.paginationIds

internal val RADIO_COUNTRY_CODES_PAGINATION_IDS: List<ComponentId> = RadioPageSet.COUNTRY_CODES.paginationIds

/** First/last/go-to ids of the plain `/radio list` page set. */
internal val RADIO_LIST_JUMP_IDS: List<ComponentId> = RadioPageSet.LIST.jumpIds

/** First/last/go-to ids of the `/radio search name` page set. */
internal val RADIO_SEARCH_NAME_JUMP_IDS: List<ComponentId> = RadioPageSet.SEARCH_NAME.jumpIds

/** First/last/go-to ids of the `/radio search countrycode` page set. */
internal val RADIO_SEARCH_COUNTRY_CODE_JUMP_IDS: List<ComponentId> =
    RadioPageSet.SEARCH_COUNTRY_CODE.jumpIds

/** First/last/go-to ids of the `/radio countrycodes` page set. */
internal val RADIO_COUNTRY_CODES_JUMP_IDS: List<ComponentId> = RadioPageSet.COUNTRY_CODES.jumpIds

/** Every go-to id that opens the radio page modal. */
internal val RADIO_GOTO_JUMP_IDS: List<ComponentId> = RadioPageSet.entries.map { it.goto }
