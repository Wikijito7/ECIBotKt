package es.wokis.commands.radio

import es.wokis.message.ComponentId

/**
 * The two `/radio search` leaves. Each owns its option name and the [RadioPageSet] that declares
 * its pagination and jump ids, mirroring Kord's separate `RadioSearchNameCommand` and
 * `RadioSearchCountryCodeCommand` registrations.
 */
enum class RadioSearchKind(
    val optionName: String,
    val pageSet: RadioPageSet,
) {
    NAME(
        optionName = RadioCommandDefinitions.SEARCH_NAME_OPTION_NAME,
        pageSet = RadioPageSet.SEARCH_NAME,
    ),
    COUNTRY_CODE(
        optionName = RadioCommandDefinitions.SEARCH_COUNTRY_CODE_OPTION_NAME,
        pageSet = RadioPageSet.SEARCH_COUNTRY_CODE,
    ),
    ;

    /** Previous arrow id, derived from the surface's [pageSet]. */
    val previousButton: ComponentId get() = pageSet.previous

    /** Next arrow id, derived from the surface's [pageSet]. */
    val nextButton: ComponentId get() = pageSet.next
}

/** Page set of this search surface; a null kind is the plain `/radio list`. */
internal fun RadioSearchKind?.toRadioPageSet(): RadioPageSet = this?.pageSet ?: RadioPageSet.LIST

/** Search kind of a station page set; the country-code flag list is not a station search. */
internal fun RadioPageSet.searchKind(): RadioSearchKind? = when (this) {
    RadioPageSet.LIST -> null
    RadioPageSet.SEARCH_NAME -> RadioSearchKind.NAME
    RadioPageSet.SEARCH_COUNTRY_CODE -> RadioSearchKind.COUNTRY_CODE
    RadioPageSet.COUNTRY_CODES -> error("The country-code list is not a station search")
}

/** Runs [query]'s page lookup against the matching catalog search. */
internal suspend fun RadioCatalogPort.search(kind: RadioSearchKind, query: String, page: Int): RadioPage? =
    when (kind) {
        RadioSearchKind.NAME -> searchByName(query, page)
        RadioSearchKind.COUNTRY_CODE -> searchByCountryCode(query, page)
    }

/** One page lookup in [kind]'s scope; a null [kind] reads the whole station list. */
internal suspend fun RadioCatalogPort.radioPage(kind: RadioSearchKind?, query: String?, page: Int): RadioPage? =
    if (kind == null) stationPage(page) else search(kind, query.orEmpty(), page)
