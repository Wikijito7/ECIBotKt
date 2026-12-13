package es.wokis.commands.radio

import es.wokis.commands.neutral.ComponentContext
import es.wokis.commands.neutral.ComponentHandler
import es.wokis.commands.neutral.ComponentResponder
import es.wokis.message.ComponentId

/**
 * Neutral go-to-page button: opens the page modal without acknowledging the message first.
 *
 * A component interaction can only be answered by a modal or an edit, never both, so there is no
 * defer here. The total shown in the input placeholder and the search term travel on the payload
 * the renderer wrote. A payload-less click — a stale or crafted interaction — renders a public
 * lookup error instead of opening a modal with a fake single-page range and teleporting the user to
 * page one.
 */
class RadioGotoButtonHandler(
    override val id: ComponentId,
    private val viewFactory: RadioMessageViewFactory,
) : ComponentHandler {

    init {
        require(isGotoButton(id)) { "Radio go-to handles only go-to ids" }
    }

    override suspend fun handle(context: ComponentContext, responder: ComponentResponder) {
        val pageCount = radioPageOrNullFromPayload(context.payload)
        if (pageCount == null) {
            responder.edit(viewFactory.createGotoLookupError(context.guildId, context.guildLocale))
            return
        }
        responder.showModal(
            viewFactory.createGotoModal(
                goto = id,
                pageCount = pageCount,
                query = radioQueryFromPayload(context.payload),
                guildId = context.guildId,
                guildDefaultLocale = context.guildLocale,
            ),
        )
    }
}
