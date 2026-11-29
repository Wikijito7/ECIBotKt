package es.wokis.commands.radio

import es.wokis.commands.neutral.ModalContext
import es.wokis.commands.neutral.ModalHandler
import es.wokis.commands.neutral.ModalSubmitResponder
import es.wokis.message.ComponentId
import es.wokis.message.MessageView

/**
 * Neutral go-to-page submission for every radio paginated surface.
 *
 * The submission is acknowledged with a public `deferEdit` before any catalog call, so the
 * interaction stays inside the 15-minute window while the current page count and the target page
 * are looked up. A page outside `1..pageCount` — or an unparsable value — renders a dedicated
 * public error instead of asking the catalog for that page, which is what used to make an upper
 * out-of-range jump fall back to the first page.
 */
class RadioGotoModalHandler(
    override val id: ComponentId,
    private val catalog: RadioCatalogPort,
    private val viewFactory: RadioMessageViewFactory,
) : ModalHandler {

    private val pageSet: RadioPageSet = requireNotNull(RadioPageSet.forGoto(id)) {
        "Radio go-to submission handles only go-to ids"
    }

    override suspend fun handle(context: ModalContext, responder: ModalSubmitResponder) {
        responder.deferEdit()
        val requestedPage = context.value.trim().toIntOrNull()
        val view = if (pageSet == RadioPageSet.COUNTRY_CODES) {
            countryCodesView(requestedPage, context)
        } else {
            catalogPageView(pageSet, requestedPage, context)
        }
        responder.edit(view)
    }

    private suspend fun catalogPageView(
        pageSet: RadioPageSet,
        requestedPage: Int?,
        context: ModalContext,
    ): MessageView {
        val interaction = context.interaction
        val kind = pageSet.searchKind()
        val query = radioQueryFromPayload(interaction.payload)
        val firstPage = if (kind != null && query == null) {
            null
        } else {
            catalog.radioPage(kind, query, FIRST_RADIO_PAGE)
        }
        val pageCount = firstPage?.maxPage
        val pageNumber = firstPage?.let { first ->
            requestedPage?.takeIf { it in FIRST_RADIO_PAGE..first.maxPage }
        }
        val page = if (pageNumber == null) {
            null
        } else if (pageNumber == FIRST_RADIO_PAGE) {
            firstPage
        } else {
            catalog.radioPage(kind, query, pageNumber)
        }
        return when {
            pageCount == null -> viewFactory.createGotoLookupError(interaction.guildId, interaction.guildLocale)
            pageNumber == null -> viewFactory.createGotoOutOfRange(
                pageCount,
                interaction.guildId,
                interaction.guildLocale,
            )
            page == null -> viewFactory.createGotoLookupError(interaction.guildId, interaction.guildLocale)
            else -> viewFactory.radioPageView(
                page = page,
                kind = kind,
                query = query,
                guildId = interaction.guildId,
                guildDefaultLocale = interaction.guildLocale,
            )
        }
    }

    private suspend fun countryCodesView(requestedPage: Int?, context: ModalContext): MessageView {
        val interaction = context.interaction
        val countryCodes = catalog.countryCodes()
        val pages = countryCodes?.let(::radioCountryCodePages).orEmpty()
        val pageNumber = requestedPage?.takeIf { page ->
            pages.isNotEmpty() && page in FIRST_RADIO_PAGE..pages.size
        }
        return when {
            countryCodes == null -> viewFactory.createGotoLookupError(interaction.guildId, interaction.guildLocale)
            pages.isEmpty() -> viewFactory.createGotoOutOfRange(
                FIRST_RADIO_PAGE,
                interaction.guildId,
                interaction.guildLocale,
            )
            pageNumber == null -> viewFactory.createGotoOutOfRange(
                pages.size,
                interaction.guildId,
                interaction.guildLocale,
            )
            else -> viewFactory.createCountryCodesPage(
                countryCodes = pages[pageNumber - 1],
                currentPage = pageNumber,
                pageCount = pages.size,
                guildId = interaction.guildId,
                guildDefaultLocale = interaction.guildLocale,
            )
        }
    }
}
