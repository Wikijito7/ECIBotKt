package es.wokis.jda.command

import es.wokis.commands.neutral.CommandHandler
import es.wokis.commands.neutral.CommandResponder
import es.wokis.commands.neutral.CommandResponse
import es.wokis.localization.CommandMessageKeys
import es.wokis.localization.GuildLocalizationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.slf4j.LoggerFactory

/**
 * Coroutine-safe JDA event router for neutral [CommandHandler]s.
 *
 * The gateway callback only identifies the handler and launches a child coroutine; all
 * handler and REST work runs off the JDA event thread. Each invocation gets its own
 * responder, so the one-defer/one-response contract is enforced per interaction.
 *
 * The router receives every slash-command event, including names it has no handler for, so an
 * unknown name is answered once with a generic ephemeral response instead of leaving the
 * interaction unacknowledged. Both router-generated failures are resolved through
 * [localizationService] using the guild's persisted locale and Discord default, so they follow the
 * same language as the rest of the command surface.
 *
 * The router owns [scope] and cancels it on [close].
 */
class JdaCommandRouter(
    handlers: List<CommandHandler>,
    private val localizationService: GuildLocalizationService,
    private val contextMapper: JdaCommandContextMapper = JdaCommandContextMapper(),
    private val responderFactory: (SlashCommandInteractionEvent) -> CommandResponder = { JdaCommandResponder(it) },
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineName("jda-command-router"),
    ),
) : ListenerAdapter(), AutoCloseable {

    private val handlers: Map<String, CommandHandler>

    init {
        require(handlers.map { it.name }.toSet().size == handlers.size) {
            "Command handler names must be unique"
        }
        this.handlers = handlers.associateBy { it.name }
    }

    override fun onSlashCommandInteraction(event: SlashCommandInteractionEvent) {
        val handler = handlers[event.name]
        scope.launch {
            if (handler == null) {
                respondUnsupportedCommand(event)
                return@launch
            }
            val responder = responderFactory(event)
            try {
                handler.handle(contextMapper.map(event), responder)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LOG.error("Command /{} failed", event.name, error)
                if (!responder.canRespond) {
                    LOG.warn(
                        "Skipping the failure response for /{} because the interaction can no longer be acknowledged",
                        event.name,
                    )
                    return@launch
                }
                try {
                    responder.respond(
                        CommandResponse(
                            localizedMessage(CommandMessageKeys.COMMAND_FAILED_GENERIC, event),
                            ephemeral = true,
                        ),
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (responseError: Exception) {
                    LOG.warn(
                        "Could not send the failure response for /{} (the interaction may already be answered)",
                        event.name,
                        responseError,
                    )
                }
            }
        }
    }

    /**
     * Acknowledges an unknown command once with an ephemeral response. A gateway failure is logged
     * and does not escape the launched coroutine; cancellation and fatal errors propagate.
     */
    private suspend fun respondUnsupportedCommand(event: SlashCommandInteractionEvent) {
        try {
            responderFactory(event).respond(
                CommandResponse(
                    localizedMessage(CommandMessageKeys.COMMAND_UNSUPPORTED, event),
                    ephemeral = true,
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            LOG.warn(
                "Could not reply to unsupported command /{} (the interaction may already be answered)",
                event.name,
                error,
            )
        }
    }

    /**
     * Resolves a router-generated message for the invoking guild, falling back to the catalog
     * default when the persisted locale cannot be read. A localization failure must never replace
     * the failure response the interaction is waiting for.
     */
    private suspend fun localizedMessage(key: String, event: SlashCommandInteractionEvent): String {
        val guild = event.guild
        val guildId = guild?.idLong?.toGuildId()
        val guildDefaultLocale = guild?.locale.toLocaleCodeOrNull()
        return try {
            localizationService.getString(key, guildId, guildDefaultLocale)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            LOG.warn("Could not resolve the localized message {}; using the default locale", key, error)
            localizationService.getDefaultString(key)
        }
    }

    override fun close() {
        scope.cancel()
    }

    private companion object {
        private val LOG = LoggerFactory.getLogger(JdaCommandRouter::class.java)
    }
}
