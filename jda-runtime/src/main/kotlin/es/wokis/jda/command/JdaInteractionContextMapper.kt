package es.wokis.jda.command

import es.wokis.commands.neutral.ComponentContext
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.UserId
import es.wokis.message.ComponentId
import net.dv8tion.jda.api.interactions.Interaction

/**
 * Shared body of the button and modal context mappers.
 *
 * Guild/client locales, guild, channel and user map identically for every interaction type, so the
 * two mappers only provide the id they resolved and the `::` state payload of their own event.
 */
internal fun interactionContext(
    interaction: Interaction,
    componentId: ComponentId,
    payload: String?,
): ComponentContext {
    val guildLocale = interaction.guild?.locale.toLocaleCodeOrNull()
    val userLocale = interaction.userLocale.toLocaleCodeOrNull()

    return ComponentContext(
        componentId = componentId,
        guildId = interaction.guild?.idLong?.toGuildId(),
        // Button and modal events expose the channel union; the id keeps the mapping valid for
        // any interaction whose channel is not materialized.
        channelId = ChannelId((interaction.channel?.idLong ?: interaction.channelIdLong).toULong()),
        userId = UserId(interaction.user.idLong.toULong()),
        locale = guildLocale ?: userLocale,
        guildLocale = guildLocale,
        userLocale = userLocale,
        payload = payload,
    )
}
