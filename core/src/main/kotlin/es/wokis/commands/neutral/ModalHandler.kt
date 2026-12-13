package es.wokis.commands.neutral

import es.wokis.message.ComponentId

/**
 * Gateway-neutral handler for one modal id.
 *
 * The modal id is `componentId::payload` (see [es.wokis.message.ModalView]), so every distinct
 * component that opens a modal owns its own handler instance.
 */
interface ModalHandler {

    val id: ComponentId

    suspend fun handle(context: ModalContext, responder: ModalSubmitResponder)
}

/**
 * Responder for one modal submission: the edit-only half of [ComponentResponder].
 *
 * A submission edits the message that carried the clicked component, so it never opens another
 * modal; [ComponentResponder.showModal] is deliberately not part of this contract.
 */
typealias ModalSubmitResponder = EditResponder
