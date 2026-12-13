package es.wokis.jda.player

import es.wokis.commands.player.AudioContentActionsPort
import es.wokis.commands.player.NextTrackResult
import es.wokis.commands.player.PlayerActionsPort
import es.wokis.commands.player.PlayerActor
import es.wokis.commands.player.PlayerQueueSnapshot
import es.wokis.commands.player.PlayerReconnectResult
import es.wokis.commands.player.PlayerVoiceTarget
import es.wokis.domain.model.ChannelId
import es.wokis.jda.command.toJdaId
import es.wokis.player.engine.PlayerEngine
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import org.slf4j.LoggerFactory

/**
 * JDA implementation of the neutral player action seams.
 *
 * It acts through the same runtime seams the `/play` and `/player` controllers use, so every
 * surface shares one engine, one voice adapter and one `#player` message per guild. No gateway type
 * crosses back: unusable guilds and failed attempts are reported through the neutral results.
 */
internal class JdaPlayerActionsPort(
    private val jda: JDA,
    private val runtime: JdaPlayerRuntime,
) : PlayerActionsPort, AudioContentActionsPort {

    override suspend fun isVoiceAvailable(actor: PlayerActor): Boolean =
        guildFor(actor)?.let { guild -> guild.callerVoiceChannel(actor) != null } == true

    override suspend fun isGuildAvailable(actor: PlayerActor): Boolean = guildFor(actor) != null

    override suspend fun pause(actor: PlayerActor): Boolean = withEngine(actor) { engine ->
        engine.snapshot().hasActiveTrack && engine.pause()
    } ?: false

    override suspend fun resume(actor: PlayerActor): Boolean = withEngine(actor) { engine ->
        engine.snapshot().hasActiveTrack && engine.resume()
    } ?: false

    override suspend fun skip(actor: PlayerActor): Boolean = withEngine(actor) { it.skip() } ?: false

    override suspend fun shuffle(actor: PlayerActor): Boolean = withEngine(actor) { it.shuffle() } ?: false

    override suspend fun stop(actor: PlayerActor): Boolean = withEngine(actor) { it.stop() } ?: false

    override suspend fun moveNext(actor: PlayerActor, input: String): NextTrackResult {
        // An unreachable guild cannot match a queued track, so it reports the search fallback.
        val engine = guildFor(actor)?.let(runtime::engineFor) ?: return NextTrackResult.NotInQueue
        return if (engine.isQueueEmpty()) {
            NextTrackResult.QueueEmpty
        } else {
            engine.moveTrackToNext(input)?.let { NextTrackResult.Moved(it.displayName) }
                ?: NextTrackResult.NotInQueue
        }
    }

    override suspend fun loadNext(actor: PlayerActor, input: String) {
        val guild = guildFor(actor) ?: return
        recordCommand(actor, guild)
        loadAndConnect(actor, guild) { engine -> engine.loadAndPlay(url = input, addToFront = true) }
    }

    override suspend fun playSound(actor: PlayerActor, soundName: String) {
        val guild = guildFor(actor) ?: return
        recordCommand(actor, guild)
        loadAndConnect(actor, guild) { engine ->
            engine.loadAndPlayMultipleWithCustomName(
                tracks = listOf(JdaSoundFiles.pathFor(soundName)),
                customName = soundName,
            )
        }
    }

    override suspend fun loadTts(actor: PlayerActor, text: String, trackName: String) {
        val guild = guildFor(actor) ?: return
        recordCommand(actor, guild)
        loadAndConnect(actor, guild) { engine ->
            engine.loadAndPlayTts(kokoroTtsUri(text), customName = trackName)
        }
    }

    override suspend fun playRadio(actor: PlayerActor, radioName: String, streamUrl: String, faviconUrl: String) {
        val guild = guildFor(actor) ?: return
        recordCommand(actor, guild)
        loadAndConnect(actor, guild) { engine ->
            engine.playRadio(
                radioName = radioName,
                radioUrl = streamUrl,
                customFavicon = faviconUrl,
            )
        }
    }

    override suspend fun disconnect(actor: PlayerActor) {
        guildFor(actor)?.let { guild -> runtime.disconnect(guild) }
    }

    override suspend fun reconnect(actor: PlayerActor): PlayerReconnectResult {
        val guild = guildFor(actor) ?: return PlayerReconnectResult.NOT_CONNECTED
        val channel = guild.callerVoiceChannel(actor) ?: return PlayerReconnectResult.NOT_CONNECTED
        return try {
            when (runtime.reconnect(guild, channel)) {
                JdaPlayerReconnectResult.Reconnected -> PlayerReconnectResult.RECONNECTED
                JdaPlayerReconnectResult.NotConnected -> PlayerReconnectResult.NOT_CONNECTED
                JdaPlayerReconnectResult.ForeignSession -> PlayerReconnectResult.FOREIGN_SESSION
                JdaPlayerReconnectResult.InProgress -> PlayerReconnectResult.IN_PROGRESS
                JdaPlayerReconnectResult.TimedOut -> PlayerReconnectResult.TIMED_OUT
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            LOG.warn("The player reconnect failed ({})", error.javaClass.simpleName)
            PlayerReconnectResult.FAILED
        }
    }

    override suspend fun snapshot(actor: PlayerActor): PlayerQueueSnapshot? =
        guildFor(actor)?.let { guild -> PlayerQueueSnapshot(guild.name, runtime.engineFor(guild).snapshot()) }

    private fun guildFor(actor: PlayerActor): Guild? = jda.getGuildById(actor.guildId.toJdaId())

    /** Kord parity: the load announces into the channel the command was used in. */
    private fun recordCommand(actor: PlayerActor, guild: Guild) {
        runtime.messagesFor(guild).recordCommand(
            channelId = actor.channelId,
            guildId = actor.guildId,
            guildLocale = actor.guildLocale,
            channelName = guild.callerVoiceChannel(actor)?.name,
        )
    }

    /**
     * Kord parity for content commands: load first, then join the caller's channel once it is live.
     *
     * Joining before the load installs the pipeline while the engine is still terminated, so the
     * send handler latches exhaustion and the loaded track is never audible. The coordinator owns
     * the `/play`-style wait and its non-fatal failure messages. A caller outside voice still loads,
     * as it did when the connect came first.
     */
    private suspend fun loadAndConnect(
        actor: PlayerActor,
        guild: Guild,
        load: suspend (PlayerEngine) -> Unit,
    ) {
        val engine = runtime.engineFor(guild)
        val channel = guild.callerVoiceChannel(actor)
        if (channel == null) {
            load(engine)
            return
        }
        val target = PlayerVoiceTarget(
            channelId = ChannelId(channel.idLong.toULong()),
            channelName = channel.name,
        )
        runtime.messagesFor(guild).loadAndConnect(target) { load(engine) }
    }

    private suspend fun <T> withEngine(actor: PlayerActor, action: suspend (PlayerEngine) -> T): T? =
        guildFor(actor)?.let { guild -> action(runtime.engineFor(guild)) }

    private companion object {
        private val LOG = LoggerFactory.getLogger(JdaPlayerActionsPort::class.java)
    }
}

/** The caller's voice channel in [this] guild, or null when the member is not in one. */
private fun Guild.callerVoiceChannel(actor: PlayerActor): VoiceChannel? =
    getMemberById(actor.userId.toJdaId())?.voiceState?.channel as? VoiceChannel
