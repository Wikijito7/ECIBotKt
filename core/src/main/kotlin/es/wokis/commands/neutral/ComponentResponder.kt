package es.wokis.commands.neutral

import es.wokis.message.MessageView
import es.wokis.message.ModalView

/**
 * Neutral responder for an interaction acknowledged by editing the message it belongs to.
 *
 * A handler defers the edit before a slow lookup and applies exactly one edit afterwards. State
 * only advances after the gateway call succeeds, so a failed operation stays retryable.
 */
interface EditResponder {

    /** Acknowledges the interaction as a message update without changing its visible content. */
    suspend fun deferEdit()

    /** Edits the clicked message with [view]; only one edit is allowed per interaction. */
    suspend fun edit(view: MessageView)
}

/**
 * Neutral responder for one component interaction: the shared [EditResponder] contract plus a
 * modal acknowledgement.
 */
interface ComponentResponder : EditResponder {

    /**
     * Acknowledges the interaction by opening [view] as a modal; the interaction is consumed, so
     * neither [deferEdit] nor [edit] may run afterwards.
     */
    suspend fun showModal(view: ModalView)
}
