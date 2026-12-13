package es.wokis.jda.command

import es.wokis.commands.neutral.CommandContext
import es.wokis.commands.neutral.CommandHandler
import es.wokis.commands.neutral.CommandResponder
import es.wokis.commands.neutral.CommandResponse
import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.GuildId
import es.wokis.domain.model.UserId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.DiscordLocale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JdaCommandRouterTest {

    private val mapper: JdaCommandContextMapper = mockk()
    private val localizationService = GuildLocalizationService(
        getGuildLocaleUseCase = GetGuildLocaleUseCase(NO_PERSISTED_LOCALE),
        catalog = LocalizationCatalog.load(),
    )
    private val event: SlashCommandInteractionEvent = mockk {
        every { name } returns COMMAND_NAME
        // A guild-less event resolves router messages through the catalog default.
        every { guild } returns null
    }
    private val context = CommandContext(
        commandName = COMMAND_NAME,
        guildId = GuildId(1uL),
        channelId = ChannelId(2uL),
        userId = UserId(3uL),
        locale = LocaleCode("en-US"),
    )

    @Test
    fun `Given a registered handler When the event arrives Then route the mapped context and its responder`() {
        val responder = RecordingResponder()
        var receivedContext: CommandContext? = null
        var receivedResponder: CommandResponder? = null
        val router = router(
            handler { commandContext, commandResponder ->
                receivedContext = commandContext
                receivedResponder = commandResponder
                commandResponder.respond(CommandResponse("ok", ephemeral = true))
            },
            responder,
        )
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertSame(context, receivedContext)
        assertSame(responder, receivedResponder)
        assertEquals(listOf(CommandResponse("ok", ephemeral = true)), responder.responses)
    }

    @Test
    fun `Given a throwing handler When the event arrives Then send one generic ephemeral failure response`() {
        val responder = RecordingResponder()
        val router = router(
            handler { _, _ -> throw IllegalStateException("boom") },
            responder,
        )
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(
            listOf(CommandResponse("The command failed. Please try again later.", ephemeral = true)),
            responder.responses,
        )
        assertTrue(responder.defers.isEmpty())
    }

    @Test
    fun `Given no matching handler When the event arrives Then reply once with the generic unsupported response`() {
        val responder = RecordingResponder()
        var responderCreated = 0
        var factoryEvent: SlashCommandInteractionEvent? = null
        val router = JdaCommandRouter(
            handlers = listOf(handler(name = "another-command") { _, _ -> }),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { receivedEvent ->
                responderCreated++
                factoryEvent = receivedEvent
                responder
            },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(1, responderCreated)
        assertSame(event, factoryEvent)
        assertEquals(
            listOf(CommandResponse("This command is not supported.", ephemeral = true)),
            responder.responses,
        )
        assertTrue(responder.defers.isEmpty())
        verify(exactly = 0) { mapper.map(any()) }
    }

    @Test
    fun `Given a Spanish guild When an unknown command arrives Then reply with the Spanish unsupported message`() {
        val responder = RecordingResponder()
        val router = JdaCommandRouter(
            handlers = emptyList(),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )

        router.onSlashCommandInteraction(spanishGuildEvent())
        router.close()

        assertEquals(
            listOf(CommandResponse("Este comando no es compatible.", ephemeral = true)),
            responder.responses,
        )
    }

    @Test
    fun `Given a Spanish guild When a handler fails Then reply with the Spanish generic failure`() {
        val responder = RecordingResponder()
        val spanishEvent = spanishGuildEvent()
        val router = JdaCommandRouter(
            handlers = listOf(handler { _, _ -> throw IllegalStateException("boom") }),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        every { mapper.map(spanishEvent) } returns context

        router.onSlashCommandInteraction(spanishEvent)
        router.close()

        assertEquals(
            listOf(
                CommandResponse(
                    "El comando falló. Inténtalo de nuevo más tarde.",
                    ephemeral = true,
                ),
            ),
            responder.responses,
        )
    }

    @Test
    fun `Given duplicate handler names When constructing the router Then reject the configuration`() {
        assertThrows(IllegalArgumentException::class.java) {
            JdaCommandRouter(
                handlers = listOf(
                    handler(name = "duplicate") { _, _ -> },
                    handler(name = "duplicate") { _, _ -> },
                ),
                localizationService = localizationService,
                contextMapper = mapper,
                responderFactory = { RecordingResponder() },
                scope = CoroutineScope(Dispatchers.Unconfined),
            )
        }
    }

    @Test
    fun `Given a handler that already answered When it fails Then keep the router alive`() {
        val responder = StrictResponder()
        val router = router(
            handler { _, commandResponder ->
                commandResponder.respond(CommandResponse("partial"))
                error("boom after response")
            },
            responder,
        )
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(listOf(CommandResponse("partial")), responder.responses)
    }

    @Test
    fun `Given a handler whose defer fails When it falls back Then skip the reply because the interaction cannot be acknowledged`() {
        val delegate = FakeInteractionResponseDelegate().apply {
            failNextDefer(IllegalStateException("defer rejected"))
        }
        val router = routerWithDelegate(delegate) { _, commandResponder ->
            runCatching { commandResponder.defer(ephemeral = true) }
            commandResponder.respond(CommandResponse("fallback", ephemeral = true))
        }
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(listOf(FakeInteractionResponseDelegate.Operation.Defer(true)), delegate.defers)
        assertTrue(delegate.replies.isEmpty(), "A terminal acknowledgement must not receive a fallback reply")
        assertTrue(delegate.edits.isEmpty())
        assertEquals(1, delegate.maxConcurrentOperations)
    }

    @Test
    fun `Given an uncaught defer failure When the event arrives Then skip the generic reply`() {
        val delegate = FakeInteractionResponseDelegate().apply {
            failNextDefer(IllegalStateException("defer rejected"))
        }
        val router = routerWithDelegate(delegate) { _, commandResponder ->
            commandResponder.defer(ephemeral = false)
        }
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(listOf(FakeInteractionResponseDelegate.Operation.Defer(false)), delegate.defers)
        assertTrue(delegate.replies.isEmpty(), "The router must not attempt a reply after a failed acknowledgement")
        assertTrue(delegate.edits.isEmpty())
        assertEquals(1, delegate.maxConcurrentOperations)
    }

    @Test
    fun `Given an uncaught immediate reply failure When the event arrives Then the router sends the generic reply`() {
        val delegate = FakeInteractionResponseDelegate().apply {
            failNextReply(IllegalStateException("reply rejected"))
        }
        val router = routerWithDelegate(delegate) { _, commandResponder ->
            commandResponder.respond(CommandResponse("initial", ephemeral = false))
        }
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertTrue(delegate.defers.isEmpty())
        assertEquals(
            listOf(
                FakeInteractionResponseDelegate.Operation.Reply("initial", false),
                FakeInteractionResponseDelegate.Operation.Reply(GENERIC_FAILURE_MESSAGE, true),
            ),
            delegate.replies,
        )
        assertTrue(delegate.edits.isEmpty())
        assertEquals(1, delegate.maxConcurrentOperations)
    }

    private fun routerWithDelegate(
        delegate: FakeInteractionResponseDelegate,
        block: suspend (CommandContext, CommandResponder) -> Unit,
    ): JdaCommandRouter = JdaCommandRouter(
        handlers = listOf(handler(block = block)),
        localizationService = localizationService,
        contextMapper = mapper,
        responderFactory = { JdaCommandResponder(delegate) },
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private fun router(handler: CommandHandler, responder: CommandResponder): JdaCommandRouter = JdaCommandRouter(
        handlers = listOf(handler),
        localizationService = localizationService,
        contextMapper = mapper,
        responderFactory = { responder },
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private fun spanishGuildEvent(): SlashCommandInteractionEvent {
        val guildMock = mockk<Guild> {
            every { idLong } returns SPAIN_GUILD_ID
            every { locale } returns DiscordLocale.SPANISH
        }
        return mockk<SlashCommandInteractionEvent> {
            every { name } returns COMMAND_NAME
            every { guild } returns guildMock
        }
    }

    private fun handler(
        name: String = COMMAND_NAME,
        block: suspend (CommandContext, CommandResponder) -> Unit,
    ): CommandHandler = object : CommandHandler {
        override val name: String = name

        override suspend fun handle(context: CommandContext, responder: CommandResponder) {
            block(context, responder)
        }
    }

    private class RecordingResponder : CommandResponder {
        val defers = mutableListOf<Boolean>()
        val responses = mutableListOf<CommandResponse>()

        override suspend fun defer(ephemeral: Boolean) {
            defers += ephemeral
        }

        override suspend fun respond(response: CommandResponse) {
            responses += response
        }
    }

    private class StrictResponder : CommandResponder {
        val responses = mutableListOf<CommandResponse>()

        override suspend fun defer(ephemeral: Boolean) = Unit

        override suspend fun respond(response: CommandResponse) {
            check(responses.isEmpty()) { "The interaction has already been answered" }
            responses += response
        }
    }

    private companion object {
        private const val COMMAND_NAME = "jda-walkthrough"
        private const val SPAIN_GUILD_ID = 777L
        private const val GENERIC_FAILURE_MESSAGE = "The command failed. Please try again later."

        private val NO_PERSISTED_LOCALE = object : LocaleRepository {
            override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = null

            override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
                error("routing tests must not persist")

            override suspend fun removeGuildLocale(guildId: GuildId) =
                error("routing tests must not persist")

            override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
        }
    }
}
