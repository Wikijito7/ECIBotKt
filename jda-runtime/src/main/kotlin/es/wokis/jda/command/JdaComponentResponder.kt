package es.wokis.jda.command

import es.wokis.commands.neutral.ComponentResponder
import es.wokis.jda.awaitRestActionCompletion
import es.wokis.jda.player.JdaMessageViewMapper
import es.wokis.message.MessageView
import es.wokis.message.ModalView
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/**
 * Narrow seam around the REST operations one interaction responder needs.
 *
 * A button delegate implements all four operations; a modal submission delegate inherits the
 * default [replyModal] rejection because a submission can never open another modal.
 */
internal interface ComponentResponseDelegate {

    suspend fun deferEdit()

    suspend fun editMessage(view: MessageView)

    suspend fun editOriginal(view: MessageView)

    /** Opens [view] as the interaction response; delegates that never open modals reject this. */
    suspend fun replyModal(view: ModalView) {
        error("A modal submission cannot open another modal")
    }
}

/**
 * JDA implementation of the neutral component responder contract, shared by button clicks and
 * modal submissions.
 *
 * A mutex enforces at most one defer and one edit per interaction, and state only advances after
 * the REST call succeeds so a failure can be retried. [showModal] is only meaningful for a click;
 * a modal submission is constructed with the edit-only delegate and therefore rejects it.
 */
class JdaComponentResponder internal constructor(
    private val delegate: ComponentResponseDelegate,
) : ComponentResponder {

    constructor(event: ButtonInteractionEvent) : this(JdaButtonResponseDelegate(event))

    constructor(event: ModalInteractionEvent) : this(JdaModalResponseDelegate(event))

    private val mutex = Mutex()
    private var deferred = false
    private var edited = false
    private var modalShown = false

    override suspend fun deferEdit() {
        mutex.withLock {
            check(!deferred) { "The interaction has already been deferred" }
            check(!edited) { "The interaction has already been edited" }
            check(!modalShown) { "The interaction has already shown a modal" }
            delegate.deferEdit()
            deferred = true
        }
    }

    override suspend fun edit(view: MessageView) {
        mutex.withLock {
            check(!edited) { "The interaction has already been edited" }
            check(!modalShown) { "The interaction has already shown a modal" }
            if (deferred) {
                delegate.editOriginal(view)
            } else {
                delegate.editMessage(view)
            }
            edited = true
        }
    }

    override suspend fun showModal(view: ModalView) {
        mutex.withLock {
            check(!deferred) { "The interaction has already been deferred" }
            check(!edited) { "The interaction has already been edited" }
            check(!modalShown) { "The interaction has already shown a modal" }
            delegate.replyModal(view)
            modalShown = true
        }
    }
}

/** [ComponentResponseDelegate] backed by a real JDA button event. */
internal class JdaButtonResponseDelegate(
    private val event: ButtonInteractionEvent,
) : ComponentResponseDelegate {

    override suspend fun deferEdit() {
        event.deferEdit().awaitRestActionCompletion()
    }

    override suspend fun editMessage(view: MessageView) {
        event.editMessage(JdaMessageViewMapper.toEditData(view)).awaitRestActionCompletion()
    }

    override suspend fun editOriginal(view: MessageView) {
        event.hook.editOriginal(JdaMessageViewMapper.toEditData(view)).awaitRestActionCompletion()
    }

    override suspend fun replyModal(view: ModalView) {
        event.replyModal(JdaMessageViewMapper.toModal(view)).awaitRestActionCompletion()
    }
}

/** [ComponentResponseDelegate] backed by a real JDA modal submission (edit-only). */
internal class JdaModalResponseDelegate(
    private val event: ModalInteractionEvent,
) : ModalResponseDelegate {

    override suspend fun deferEdit() {
        event.deferEdit().awaitRestActionCompletion()
    }

    override suspend fun editMessage(view: MessageView) {
        event.editMessage(JdaMessageViewMapper.toEditData(view)).awaitRestActionCompletion()
    }

    override suspend fun editOriginal(view: MessageView) {
        event.hook.editOriginal(JdaMessageViewMapper.toEditData(view)).awaitRestActionCompletion()
    }
}
