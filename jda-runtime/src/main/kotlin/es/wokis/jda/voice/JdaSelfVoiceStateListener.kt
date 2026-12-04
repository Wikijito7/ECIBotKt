package es.wokis.jda.voice

import es.wokis.jda.player.JdaPlayerRuntime
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.slf4j.LoggerFactory

private val LOG = LoggerFactory.getLogger(JdaSelfVoiceStateListener::class.java)

/**
 * Kord parity for `Bot.kt`'s self `VoiceStateUpdateEvent` handler: when the bot leaves a channel
 * (or is moved to none), the guild engine stops and its voice session is dropped.
 *
 * Every failure is contained here or in the runtime, so a broken guild can never kill the listener.
 */
internal class JdaSelfVoiceStateListener(
    private val runtime: JdaPlayerRuntime,
) : ListenerAdapter() {

    override fun onGuildVoiceUpdate(event: GuildVoiceUpdateEvent) {
        if (event.member.idLong != event.jda.selfUser.idLong) return
        if (event.channelJoined != null) return
        try {
            runtime.handleSelfVoiceDisconnected(event.guild)
        } catch (error: Exception) {
            LOG.warn(
                "Could not handle the bot's own voice disconnect in guild {}",
                event.guild.idLong,
                error,
            )
        }
    }
}
