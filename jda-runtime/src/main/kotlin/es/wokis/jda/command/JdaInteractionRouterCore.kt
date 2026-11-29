package es.wokis.jda.command

import es.wokis.message.ComponentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/** Scope owned by one router, named so its worker threads are identifiable. */
internal fun jdaRouterScope(name: String): CoroutineScope =
    CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName(name))

/**
 * Shared core of the JDA interaction routers: unique handler ids, the owned coroutine scope and a
 * dispatch that keeps one handler failure contained inside its own interaction.
 *
 * Both the button and the modal router delegate their bookkeeping here, so the uniqueness rule,
 * the scope lifetime and the error containment cannot drift apart.
 */
internal class JdaInteractionRouterCore<H : Any>(
    handlers: List<H>,
    idOf: (H) -> ComponentId,
    duplicateMessage: String,
    private val scope: CoroutineScope,
) : AutoCloseable {

    private val handlers: Map<ComponentId, H>

    init {
        require(handlers.map(idOf).toSet().size == handlers.size) { duplicateMessage }
        this.handlers = handlers.associateBy(idOf)
    }

    /** The handler registered for [id], or null when this router does not own it. */
    fun handler(id: ComponentId): H? = handlers[id]

    /** Launches [block] on the router scope, containing every failure except cancellation. */
    fun dispatch(customId: String, kind: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LOG.error("{} '{}' failed", kind, customId, error)
            }
        }
    }

    override fun close() {
        scope.cancel()
    }

    private companion object {
        private val LOG = LoggerFactory.getLogger(JdaInteractionRouterCore::class.java)
    }
}
