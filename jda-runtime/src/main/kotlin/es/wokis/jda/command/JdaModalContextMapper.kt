package es.wokis.jda.command

import es.wokis.commands.neutral.ModalContext
import es.wokis.message.ComponentId
import es.wokis.message.ModalView
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent

/**
 * Maps a JDA modal submission to the neutral modal context through the shared interaction mapping.
 *
 * The submitted modal id is `componentId::payload`, so it resolves to the same component and
 * payload the clicked button carried; the single text input becomes [ModalContext.value].
 */
class JdaModalContextMapper {

    fun map(event: ModalInteractionEvent, componentId: ComponentId): ModalContext = ModalContext(
        interaction = interactionContext(event, componentId, ComponentId.payloadFrom(event.modalId)),
        value = event.getValue(ModalView.INPUT_ID)?.asString.orEmpty(),
    )
}
