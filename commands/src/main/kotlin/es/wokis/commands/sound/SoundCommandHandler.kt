package es.wokis.commands.sound

import es.wokis.commands.neutral.CommandContext
import es.wokis.commands.neutral.CommandHandler
import es.wokis.commands.neutral.CommandResponder
import es.wokis.commands.player.AudioContentActionsPort
import es.wokis.commands.player.PlayerCommandDefinitions
import es.wokis.commands.player.message
import es.wokis.commands.player.requireVoiceActor
import es.wokis.commands.player.respondLocalized
import es.wokis.commands.player.respondLocalizedFormat
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.PlayerMessageKeys
import es.wokis.player.PlayerMessagePort
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Neutral `/sound`, mirroring Kord's play-by-name flow.
 *
 * Kord answers `searching_song` and then `no_matches` when the name is unknown; the interaction
 * carries the searching reply and the miss arrives as a second chat message. A missing or blank
 * name answers the matching localized error instead.
 */
class SoundCommandHandler(
    private val actions: AudioContentActionsPort,
    private val soundsCatalog: SoundsCatalogPort,
    private val localizationService: GuildLocalizationService,
    private val messagePort: PlayerMessagePort,
) : CommandHandler {

    override val name: String = PlayerCommandDefinitions.SOUND_COMMAND_NAME

    override suspend fun handle(context: CommandContext, responder: CommandResponder) {
        val soundName = context.stringOptions[PlayerCommandDefinitions.SOUND_OPTION_NAME]
            ?.takeIf(String::isNotEmpty)
        if (soundName == null) {
            responder.respondLocalizedFormat(
                localizationService,
                PlayerMessageKeys.ERROR_NO_CONTENT_PROVIDED,
                context,
                PlayerCommandDefinitions.SOUND_OPTION_NAME,
            )
            return
        }

        val actor = responder.requireVoiceActor(context, actions, localizationService) ?: return
        responder.respondLocalized(localizationService, PlayerMessageKeys.SEARCHING_SONG, context)
        if (!soundsCatalog.soundExists(soundName)) {
            announceNoMatches(context, soundName)
            return
        }

        actions.playSound(actor, soundName)
    }

    private suspend fun announceNoMatches(context: CommandContext, soundName: String) {
        try {
            messagePort.send(
                channelId = context.channelId,
                content = localizationService.message(PlayerMessageKeys.NO_MATCHES, context, soundName),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            LOG.warn("Could not announce the missing sound", error)
        }
    }

    private companion object {
        private val LOG = LoggerFactory.getLogger(SoundCommandHandler::class.java)
    }
}
