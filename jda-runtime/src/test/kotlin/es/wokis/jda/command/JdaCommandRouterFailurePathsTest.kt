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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.DiscordLocale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.coroutines.coroutineContext

/**
 * Failure and lifecycle paths of [JdaCommandRouter]. The injected scope dispatches eagerly so
 * assertions run after the launched coroutine finished; default collaborators are exercised
 * separately with real wait points instead of assuming a dispatch order.
 */
class JdaCommandRouterFailurePathsTest {

    private val mapper: JdaCommandContextMapper = mockk()
    private val localizationService = GuildLocalizationService(
        getGuildLocaleUseCase = GetGuildLocaleUseCase(NO_PERSISTED_LOCALE),
        catalog = LocalizationCatalog.load(),
    )
    private val event: SlashCommandInteractionEvent = mockk {
        every { name } returns COMMAND_NAME
        // Guild-less events resolve router messages through the catalog default.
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
    fun `Given a handler that is cancelled When the event arrives Then propagate it without replying`() {
        val failures = mutableListOf<Throwable>()
        val responder = ThrowingResponder { IllegalStateException("the router must not reply") }
        var commandJob: Job? = null
        val router = JdaCommandRouter(
            handlers = listOf(
                handler { _, _ ->
                    commandJob = coroutineContext[Job]
                    throw CancellationException("command cancelled")
                },
            ),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = collectingScope(failures),
        )
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertTrue(responder.responses.isEmpty(), "A cancelled handler must not receive a failure reply")
        assertTrue(requireNotNull(commandJob).isCancelled, "The cancellation must reach the launched coroutine")
        assertTrue(failures.isEmpty(), "Cancellation must not surface as an uncaught coroutine error")
    }

    @Test
    fun `Given a cancelled failure reply When the handler fails Then propagate it without a second attempt`() {
        val responder = ThrowingResponder { CancellationException("the interaction was cancelled") }
        val router = JdaCommandRouter(
            handlers = listOf(handler { _, _ -> throw IllegalStateException("boom") }),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(
            listOf(CommandResponse(GENERIC_FAILURE_MESSAGE, ephemeral = true)),
            responder.responses,
            "The generic fallback must be attempted exactly once",
        )
        assertTrue(requireNotNull(responder.commandJob).isCancelled)
    }

    @Test
    fun `Given a failing unsupported reply When handled Then log it and complete the coroutine`() {
        val failures = mutableListOf<Throwable>()
        val responder = ThrowingResponder { IllegalStateException("interaction already acknowledged") }
        val router = JdaCommandRouter(
            handlers = emptyList(),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = collectingScope(failures),
        )

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(
            listOf(CommandResponse(UNSUPPORTED_COMMAND_MESSAGE, ephemeral = true)),
            responder.responses,
        )
        val commandJob = requireNotNull(responder.commandJob)
        assertTrue(commandJob.isCompleted)
        assertFalse(commandJob.isCancelled, "A handled fallback error must not cancel the coroutine")
        assertTrue(failures.isEmpty(), "A handled fallback error must not surface as an uncaught coroutine error")
    }

    @Test
    fun `Given a cancelled unsupported reply When handled Then propagate the cancellation`() {
        val failures = mutableListOf<Throwable>()
        val responder = ThrowingResponder { CancellationException("interaction cancelled") }
        val router = JdaCommandRouter(
            handlers = emptyList(),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = collectingScope(failures),
        )

        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(
            listOf(CommandResponse(UNSUPPORTED_COMMAND_MESSAGE, ephemeral = true)),
            responder.responses,
        )
        assertTrue(requireNotNull(responder.commandJob).isCancelled)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `Given repeated handler and fallback failures When events arrive Then keep the router alive`() {
        val failures = mutableListOf<Throwable>()
        val responder = ThrowingResponder { IllegalStateException("interaction already acknowledged") }
        val router = JdaCommandRouter(
            handlers = listOf(handler { _, _ -> throw IllegalStateException("boom") }),
            localizationService = localizationService,
            contextMapper = mapper,
            responderFactory = { responder },
            scope = collectingScope(failures),
        )
        every { mapper.map(event) } returns context

        router.onSlashCommandInteraction(event)
        router.onSlashCommandInteraction(event)
        router.close()

        assertEquals(2, responder.responses.size, "Every event must be routed even after a double failure")
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `Given a locale repository that fails When a handler fails Then reply the default catalog string`() {
        val failures = mutableListOf<Throwable>()
        val responder = ThrowingResponder { IllegalStateException("interaction already acknowledged") }
        val guildMock = mockk<Guild> {
            every { idLong } returns 10L
            // A Spanish default must not hide the fallback: reading the persisted locale throws first.
            every { locale } returns DiscordLocale.SPANISH
        }
        val localeEvent = mockk<SlashCommandInteractionEvent> {
            every { name } returns COMMAND_NAME
            every { guild } returns guildMock
        }
        val router = JdaCommandRouter(
            handlers = listOf(handler { _, _ -> throw IllegalStateException("boom") }),
            localizationService = GuildLocalizationService(
                getGuildLocaleUseCase = GetGuildLocaleUseCase(FAILING_LOCALE_REPOSITORY),
                catalog = LocalizationCatalog.load(),
            ),
            contextMapper = mapper,
            responderFactory = { responder },
            scope = collectingScope(failures),
        )
        every { mapper.map(localeEvent) } returns context

        router.onSlashCommandInteraction(localeEvent)
        router.close()

        assertEquals(
            listOf(CommandResponse(GENERIC_FAILURE_MESSAGE, ephemeral = true)),
            responder.responses,
            "A localization failure must still send the default-locale failure response",
        )
        assertTrue(failures.isEmpty(), "The localization failure must be handled inside the router")
    }

    @Test
    fun `Given only handlers When the event arrives Then use the default mapper, responder and scope`() {
        val realEvent = guildEvent()
        val handled = CompletableDeferred<CommandContext>()
        var receivedResponder: CommandResponder? = null
        val router = JdaCommandRouter(
            handlers = listOf(
                handler { commandContext, responder ->
                    receivedResponder = responder
                    handled.complete(commandContext)
                },
            ),
            localizationService = localizationService,
        )

        try {
            router.onSlashCommandInteraction(realEvent)
            val mappedContext = runBlocking { withTimeout(TEST_TIMEOUT_MILLIS) { handled.await() } }

            assertEquals(COMMAND_NAME, mappedContext.commandName)
            assertEquals(GuildId(10uL), mappedContext.guildId)
            assertEquals(ChannelId(20uL), mappedContext.channelId)
            assertEquals(UserId(30uL), mappedContext.userId)
            assertEquals(LocaleCode("en-US"), mappedContext.locale)
            assertTrue(receivedResponder is JdaCommandResponder)
        } finally {
            router.close()
        }
    }

    @Test
    fun `Given the default scope When the router closes Then cancel the in-flight command`() {
        val realEvent = guildEvent()
        val started = CompletableDeferred<Job>()
        val router = JdaCommandRouter(
            handlers = listOf(
                handler { _, _ ->
                    started.complete(requireNotNull(coroutineContext[Job]))
                    awaitCancellation()
                },
            ),
            localizationService = localizationService,
        )

        try {
            router.onSlashCommandInteraction(realEvent)
            val commandJob = runBlocking { withTimeout(TEST_TIMEOUT_MILLIS) { started.await() } }
            router.close()
            runBlocking { withTimeout(TEST_TIMEOUT_MILLIS) { commandJob.join() } }

            assertTrue(commandJob.isCancelled)
            assertTrue(commandJob.isCompleted)
        } finally {
            router.close()
        }
    }

    private fun collectingScope(failures: MutableList<Throwable>): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Unconfined +
            CoroutineExceptionHandler { _, error -> failures += error },
    )

    private fun handler(
        name: String = COMMAND_NAME,
        block: suspend (CommandContext, CommandResponder) -> Unit,
    ): CommandHandler = object : CommandHandler {
        override val name: String = name

        override suspend fun handle(context: CommandContext, responder: CommandResponder) {
            block(context, responder)
        }
    }

    private fun guildEvent(): SlashCommandInteractionEvent {
        val guild = mockk<Guild> {
            every { idLong } returns 10L
            every { locale } returns DiscordLocale.ENGLISH_US
        }
        val channel = mockk<MessageChannelUnion> {
            every { idLong } returns 20L
        }
        val user = mockk<User> {
            every { idLong } returns 30L
        }
        return mockk<SlashCommandInteractionEvent>().also { slashEvent ->
            every { slashEvent.name } returns COMMAND_NAME
            every { slashEvent.guild } returns guild
            every { slashEvent.channel } returns channel
            every { slashEvent.user } returns user
            every { slashEvent.userLocale } returns DiscordLocale.ENGLISH_US
            every { slashEvent.options } returns emptyList()
            every { slashEvent.subcommandGroup } returns null
            every { slashEvent.subcommandName } returns null
        }
    }

    private class ThrowingResponder(
        private val error: () -> Throwable,
    ) : CommandResponder {

        val responses = mutableListOf<CommandResponse>()
        var commandJob: Job? = null
            private set

        override suspend fun defer(ephemeral: Boolean) = Unit

        override suspend fun respond(response: CommandResponse) {
            responses += response
            commandJob = coroutineContext[Job]
            throw error()
        }
    }

    private companion object {
        private const val COMMAND_NAME = "jda-walkthrough"
        private const val GENERIC_FAILURE_MESSAGE = "The command failed. Please try again later."
        private const val UNSUPPORTED_COMMAND_MESSAGE = "This command is not supported."
        private const val TEST_TIMEOUT_MILLIS = 10_000L

        private val NO_PERSISTED_LOCALE = object : LocaleRepository {
            override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = null

            override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
                error("routing tests must not persist")

            override suspend fun removeGuildLocale(guildId: GuildId) =
                error("routing tests must not persist")

            override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
        }

        private val FAILING_LOCALE_REPOSITORY = object : LocaleRepository {
            override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? =
                error("locale store unavailable")

            override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
                error("routing tests must not persist")

            override suspend fun removeGuildLocale(guildId: GuildId) =
                error("routing tests must not persist")

            override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
        }
    }
}
