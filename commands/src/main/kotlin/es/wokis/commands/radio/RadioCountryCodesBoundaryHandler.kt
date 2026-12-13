package es.wokis.commands.radio

import es.wokis.commands.neutral.ComponentContext
import es.wokis.commands.neutral.ComponentHandler
import es.wokis.commands.neutral.ComponentResponder
import es.wokis.message.ComponentId

/**
 * Neutral first/last jump for `/radio countrycodes`.
 *
 * The whole country-code list is fetched once, chunked into pages, and the boundary page is
 * rendered with the same flag layout as the arrow pagination. The clicked button carries its
 * absolute target page like every other jump control, so a stale payload is clamped against the
 * freshly counted pages; a payload-less last click falls back to the last page instead of
 * teleporting to the first one.
 */
class RadioCountryCodesBoundaryHandler(
    override val id: ComponentId,
    private val catalog: RadioCatalogPort,
    private val viewFactory: RadioMessageViewFactory,
) : ComponentHandler {

    private val pageSet: RadioPageSet = RadioPageSet.COUNTRY_CODES
    private val toFirst: Boolean = id == pageSet.first

    init {
        require(id in pageSet.boundaryIds) {
            "Country-code boundary handles only the country-code first/last ids"
        }
    }

    override suspend fun handle(context: ComponentContext, responder: ComponentResponder) {
        responder.deferEdit()
        val countryCodes = catalog.countryCodes()
        if (countryCodes == null) {
            responder.edit(viewFactory.createGotoLookupError(context.guildId, context.guildLocale))
            return
        }
        val pages = radioCountryCodePages(countryCodes)
        if (pages.isEmpty()) {
            responder.edit(
                viewFactory.createGotoOutOfRange(
                    FIRST_RADIO_PAGE,
                    context.guildId,
                    context.guildLocale,
                ),
            )
            return
        }
        val page = radioBoundaryTarget(toFirst, context.payload, pages.size)
        responder.edit(
            viewFactory.createCountryCodesPage(
                countryCodes = pages[page - 1],
                currentPage = page,
                pageCount = pages.size,
                guildId = context.guildId,
                guildDefaultLocale = context.guildLocale,
            ),
        )
    }
}
