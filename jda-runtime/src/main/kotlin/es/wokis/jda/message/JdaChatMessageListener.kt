package es.wokis.jda.message

import es.wokis.chat.ChatLinkProcessor
import es.wokis.domain.model.GuildId
import es.wokis.jda.awaitRestActionCompletion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.emoji.Emoji
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.slf4j.LoggerFactory

private val LOG = LoggerFactory.getLogger("es.wokis.jda.message.JdaChatMessageListener")

/**
 * JDA adapter for the legacy Kord message pipeline: content reactions plus fixed-link reposting.
 *
 * Reactions are awaited before the delete so the emoji calls do not race the message removal; the
 * two steps fail independently, mirroring the two Kord coroutines. No [Exception] escapes the scope
 * (an [Error] or a [CancellationException] is rethrown).
 */
class JdaChatMessageListener(
    private val processor: ChatLinkProcessor,
) : ListenerAdapter(), AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onMessageReceived(event: MessageReceivedEvent) {
        if (event.author.isBot || event.isWebhookMessage) return
        val message = event.message
        val guildId = if (event.isFromGuild) GuildId(event.guild.idLong.toULong()) else null
        scope.launch { handle(message, guildId) }
    }

    override fun close() {
        scope.cancel()
    }

    private suspend fun handle(message: Message, guildId: GuildId?) {
        runStep {
            ChatLinkProcessor.reactionsFor(message.author.idLong, message.contentRaw).forEach { emoji ->
                message.addReaction(Emoji.fromUnicode(emoji)).awaitRestActionCompletion()
            }
        }
        runStep { repostFixedLink(message, guildId) }
    }

    private suspend fun repostFixedLink(message: Message, guildId: GuildId?) {
        val fixed = processor.fix(message.contentRaw) ?: return
        val text = processor.format(guildId, message.author.asMention, fixed)
        message.delete().awaitRestActionCompletion()
        message.channel.sendMessage(text).awaitRestActionCompletion()
    }

    private suspend fun runStep(step: suspend () -> Unit) {
        try {
            step()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Error) {
            throw error
        } catch (error: Exception) {
            LOG.warn("Chat message step failed ({})", error.javaClass.simpleName)
        }
    }
}
