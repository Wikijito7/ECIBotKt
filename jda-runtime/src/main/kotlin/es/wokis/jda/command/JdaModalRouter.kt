package es.wokis.jda.command

import es.wokis.commands.neutral.ModalHandler
import es.wokis.commands.neutral.ModalSubmitResponder
import es.wokis.message.ComponentId
import kotlinx.coroutines.CoroutineScope
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.slf4j.LoggerFactory

/**
 * Coroutine-safe JDA router for neutral [ModalHandler]s.
 *
 * The gateway callback only resolves the modal id and launches a child coroutine, so handler and
 * REST work never runs on the JDA event thread. An unknown modal id is logged and ignored, never
 * acknowledged, because the modal handler that rendered it may have been removed by a restart.
 *
 * The router owns [scope] and cancels it on [close]; the shared [JdaInteractionRouterCore] applies
 * the same unique-id, scope and containment rules as the component router.
 */
class JdaModalRouter(
    handlers: List<ModalHandler>,
    private val contextMapper: JdaModalContextMapper = JdaModalContextMapper(),
    private val responderFactory: (ModalInteractionEvent) -> ModalSubmitResponder = { JdaModalResponder(it) },
    scope: CoroutineScope = jdaRouterScope("jda-modal-router"),
) : ListenerAdapter(), AutoCloseable {

    private val core = JdaInteractionRouterCore(
        handlers = handlers,
        idOf = ModalHandler::id,
        duplicateMessage = "Modal handler ids must be unique",
        scope = scope,
    )

    override fun onModalInteraction(event: ModalInteractionEvent) {
        val componentId = ComponentId.fromCustomId(event.modalId)
        if (componentId == null) {
            LOG.warn("Ignoring a modal with unknown component id '{}'", event.modalId)
            return
        }
        val handler = core.handler(componentId)
        if (handler == null) {
            LOG.warn("Ignoring modal '{}' without a registered handler", event.modalId)
            return
        }
        val context = contextMapper.map(event, componentId)
        core.dispatch(event.modalId, "Modal") {
            handler.handle(context, responderFactory(event))
        }
    }

    override fun close() {
        core.close()
    }

    private companion object {
        private val LOG = LoggerFactory.getLogger(JdaModalRouter::class.java)
    }
}
