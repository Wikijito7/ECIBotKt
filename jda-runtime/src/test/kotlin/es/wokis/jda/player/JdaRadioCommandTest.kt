package es.wokis.jda.player

import es.wokis.commands.neutral.CommandContext
import es.wokis.commands.neutral.CommandHandler
import es.wokis.commands.neutral.CommandResponder
import es.wokis.commands.radio.RadioCommandDefinitions
import es.wokis.commands.radio.RadioCommandHandler
import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.GuildId
import es.wokis.domain.model.UserId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The JDA `/radio` adapter keeps Kord's public reply: it defers with `ephemeral = false` before the
 * neutral handler runs, so the paginated radio page is always visible to the whole channel.
 */
class JdaRadioCommandTest {

    private val localization = GuildLocalizationService(
        getGuildLocaleUseCase = GetGuildLocaleUseCase(EmptyLocaleRepository()),
        catalog = LocalizationCatalog.load(),
    )
    private val listHandler: CommandHandler = mockk(relaxed = true)

    @Test
    fun `Given a radio invocation When handled Then defer publicly before the neutral handler runs`() = runTest {
        val order = mutableListOf<String>()
        val responder: CommandResponder = mockk()
        coEvery { responder.defer(ephemeral = false) } coAnswers { order += "defer" }
        coEvery { listHandler.handle(any(), any()) } coAnswers { order += "delegate" }
        val command = JdaRadioCommand(radioHandler(), localization)

        command.handle(context(subcommand = RadioCommandDefinitions.LIST_COMMAND_NAME), responder)

        assertEquals(listOf("defer", "delegate"), order)
        coVerify(exactly = 1) { responder.defer(ephemeral = false) }
        coVerify(exactly = 0) { responder.defer(ephemeral = true) }
    }

    @Test
    fun `Given the radio adapter When inspected Then it exposes the group command name`() {
        assertEquals(RadioCommandDefinitions.RADIO_COMMAND_NAME, JdaRadioCommand(radioHandler(), localization).name)
    }

    private fun radioHandler(): RadioCommandHandler = RadioCommandHandler(
        play = mockk(relaxed = true),
        list = listHandler,
        searchByName = mockk(relaxed = true),
        searchByCountryCode = mockk(relaxed = true),
        random = mockk(relaxed = true),
        countryCodes = mockk(relaxed = true),
        localizationService = localization,
    )

    private fun context(subcommand: String): CommandContext = CommandContext(
        commandName = RadioCommandDefinitions.RADIO_COMMAND_NAME,
        guildId = GuildId(42uL),
        channelId = ChannelId(43uL),
        userId = UserId(44uL),
        locale = LocaleCode("en-US"),
        subcommand = subcommand,
    )

    private class EmptyLocaleRepository : LocaleRepository {
        override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = null

        override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
            error("radio command tests must not persist")

        override suspend fun removeGuildLocale(guildId: GuildId) =
            error("radio command tests must not persist")

        override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
    }
}
