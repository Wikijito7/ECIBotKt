package es.wokis.jda.command

import es.wokis.commands.neutral.ComponentContext
import es.wokis.message.ComponentId
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/**
 * Maps a JDA button event to the neutral component context through the shared interaction mapping.
 *
 * The `::` state payload of the clicked custom id is forwarded untouched, so stateful components can
 * recompute their state without reading the rendered message.
 */
class JdaComponentContextMapper {

    fun map(event: ButtonInteractionEvent, componentId: ComponentId): ComponentContext =
        interactionContext(event, componentId, ComponentId.payloadFrom(event.componentId))
}
