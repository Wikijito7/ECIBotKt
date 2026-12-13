package es.wokis.commands.radio

import es.wokis.commands.neutral.ComponentContext
import es.wokis.commands.neutral.ComponentHandler
import es.wokis.commands.neutral.ComponentResponder
import es.wokis.message.ComponentId

/**
 * Neutral radio jump pagination for the list and search surfaces: First/Last carry the absolute
 * target page in the payload, so a click clamps it into the catalog's freshly reported page range
 * and refetches the page only when the clamp moved it. A search kind keeps its query on every
 * response; a stale search payload without a query renders a public lookup error instead of
 * acknowledging forever.
 */
class RadioJumpPaginationHandler(
    override val id: ComponentId,
    private val catalog: RadioCatalogPort,
    private val viewFactory: RadioMessageViewFactory,
    private val kind: RadioSearchKind? = null,
) : ComponentHandler {

    private val pageSet: RadioPageSet = kind.toRadioPageSet()

    init {
        require(id in pageSet.boundaryIds) {
            "Radio jump pagination handles only the first/last ids of its page set"
        }
    }

    override suspend fun handle(context: ComponentContext, responder: ComponentResponder) {
        responder.deferEdit()
        val query = radioQueryFromPayload(context.payload)
        if (kind != null && query == null) {
            responder.edit(viewFactory.createGotoLookupError(context.guildId, context.guildLocale))
            return
        }
        val requested = radioPageOrNullFromPayload(context.payload)
        val probePage = requested ?: FIRST_RADIO_PAGE
        val firstProbe = catalog.radioPage(kind, query, probePage)
        // An out-of-range stale page may not be served; page one still reports the current max.
        val probe = firstProbe ?: if (probePage == FIRST_RADIO_PAGE) {
            null
        } else {
            catalog.radioPage(kind, query, FIRST_RADIO_PAGE)
        }
        val pageCount = probe?.maxPage ?: FIRST_RADIO_PAGE
        val target = requested?.let { coerceRadioPage(it, pageCount) }
            ?: if (isLastButton(id)) pageCount else FIRST_RADIO_PAGE
        // A stale button may point past the last page; only refetch when the clamp moved the page.
        val page = if (probe?.currentPage == target) probe else catalog.radioPage(kind, query, target)
        responder.edit(
            viewFactory.radioPageView(
                page = page,
                kind = kind,
                query = query,
                guildId = context.guildId,
                guildDefaultLocale = context.guildLocale,
            ),
        )
    }
}
