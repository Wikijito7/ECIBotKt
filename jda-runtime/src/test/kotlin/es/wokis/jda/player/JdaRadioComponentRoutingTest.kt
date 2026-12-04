package es.wokis.jda.player

import es.wokis.commands.neutral.ComponentContext
import es.wokis.commands.neutral.ComponentHandler
import es.wokis.commands.neutral.ComponentResponder
import es.wokis.commands.radio.RadioCatalogPort
import es.wokis.commands.radio.RadioCountryCodesPaginationHandler
import es.wokis.commands.radio.RadioGotoButtonHandler
import es.wokis.commands.radio.RadioMessageViewFactory
import es.wokis.commands.radio.RadioPageSet
import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.GuildId
import es.wokis.domain.model.UserId
import es.wokis.jda.command.JdaComponentContextMapper
import es.wokis.jda.command.JdaComponentRouter
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import es.wokis.message.ButtonView
import es.wokis.message.ComponentId
import es.wokis.message.MessageView
import es.wokis.message.ModalView
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The radio arrows and jumps are declared by the neutral command surface and routed by the JDA
 * component router, including the country-code pair the accepted routing fix requires.
 *
 * A paginated radio page renders a single action row: first, previous, go-to, next, last. The old
 * disabled page indicator is gone, so each go-to id is one live modal trigger instead of a second,
 * dead control that reused the same id.
 */
class JdaRadioComponentRoutingTest {

    @Test
    fun `Given the radio id sets When inspected Then each pair is exactly Kord's two arrows`() {
        assertEquals(listOf(ComponentId.RADIO_LIST_PREVIOUS, ComponentId.RADIO_LIST_NEXT), RADIO_LIST_PAGINATION_IDS)
        assertEquals(
            listOf(ComponentId.RADIO_SEARCH_NAME_PREVIOUS, ComponentId.RADIO_SEARCH_NAME_NEXT),
            RADIO_SEARCH_NAME_PAGINATION_IDS,
        )
        assertEquals(
            listOf(ComponentId.RADIO_SEARCH_COUNTRY_CODE_PREVIOUS, ComponentId.RADIO_SEARCH_COUNTRY_CODE_NEXT),
            RADIO_SEARCH_COUNTRY_CODE_PAGINATION_IDS,
        )
        assertEquals(
            listOf(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, ComponentId.RADIO_COUNTRYCODES_NEXT),
            RADIO_COUNTRY_CODES_PAGINATION_IDS,
        )
    }

    @Test
    fun `Given the radio jump id sets When inspected Then each page set owns its first last and go-to ids`() {
        assertEquals(
            listOf(ComponentId.RADIO_LIST_FIRST, ComponentId.RADIO_LIST_LAST, ComponentId.RADIO_LIST_GOTO),
            RADIO_LIST_JUMP_IDS,
        )
        assertEquals(
            listOf(
                ComponentId.RADIO_SEARCH_NAME_FIRST,
                ComponentId.RADIO_SEARCH_NAME_LAST,
                ComponentId.RADIO_SEARCH_NAME_GOTO,
            ),
            RADIO_SEARCH_NAME_JUMP_IDS,
        )
        assertEquals(
            listOf(
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_FIRST,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_GOTO,
            ),
            RADIO_SEARCH_COUNTRY_CODE_JUMP_IDS,
        )
        assertEquals(
            listOf(
                ComponentId.RADIO_COUNTRYCODES_FIRST,
                ComponentId.RADIO_COUNTRYCODES_LAST,
                ComponentId.RADIO_COUNTRYCODES_GOTO,
            ),
            RADIO_COUNTRY_CODES_JUMP_IDS,
        )
        assertEquals(RadioPageSet.entries.map { it.goto }, RADIO_GOTO_JUMP_IDS)
    }

    @Test
    fun `Given every routed id set When compared Then 30 distinct ids are routed without overlaps`() {
        val arrows = PLAYER_BUTTON_IDS + QUEUE_PAGINATION_IDS + SOUNDS_PAGINATION_IDS +
            RADIO_LIST_PAGINATION_IDS + RADIO_SEARCH_NAME_PAGINATION_IDS +
            RADIO_SEARCH_COUNTRY_CODE_PAGINATION_IDS + RADIO_COUNTRY_CODES_PAGINATION_IDS
        val jumps = RADIO_LIST_JUMP_IDS + RADIO_SEARCH_NAME_JUMP_IDS +
            RADIO_SEARCH_COUNTRY_CODE_JUMP_IDS + RADIO_COUNTRY_CODES_JUMP_IDS
        val routed = arrows + jumps
        val boundaries = jumps.filterNot { id -> id in RADIO_GOTO_JUMP_IDS }

        assertEquals(18, arrows.distinct().size)
        assertEquals(12, jumps.distinct().size)
        assertEquals(8, boundaries.distinct().size)
        assertEquals(4, RADIO_GOTO_JUMP_IDS.size)
        assertEquals(30, routed.distinct().size)
        assertEquals(30, routed.size)
        assertTrue(jumps.none { id -> id in arrows })
        assertTrue(RADIO_LIST_JUMP_IDS.none { id -> id in PLAYER_BUTTON_IDS + QUEUE_PAGINATION_IDS })
        assertTrue(RADIO_SEARCH_COUNTRY_CODE_JUMP_IDS.none { id -> id in RADIO_SEARCH_NAME_JUMP_IDS })
    }

    @Test
    fun `Given the radio jump ids When inspected Then every go-to id is one control and never a page indicator`() {
        val jumps = RADIO_LIST_JUMP_IDS + RADIO_SEARCH_NAME_JUMP_IDS +
            RADIO_SEARCH_COUNTRY_CODE_JUMP_IDS + RADIO_COUNTRY_CODES_JUMP_IDS

        RADIO_GOTO_JUMP_IDS.forEach { goto ->
            assertEquals(
                1,
                jumps.count { id -> id == goto },
                "${goto.value} must be a single live go-to control, not also a disabled page indicator",
            )
        }
        assertEquals(
            RadioPageSet.entries.flatMap { set -> set.boundaryIds },
            jumps.filterNot { id -> id in RADIO_GOTO_JUMP_IDS },
            "the jump ids are first/last boundaries plus exactly one go-to id per page set",
        )
        assertEquals(RadioPageSet.entries.map { set -> set.goto }, RADIO_GOTO_JUMP_IDS)
        assertEquals(RadioPageSet.entries.size, RADIO_GOTO_JUMP_IDS.distinct().size)
    }

    @Test
    fun `Given the bootstrap radio handlers When a country arrow is clicked Then page two is edited`() = runTest {
        val fixture = RoutingFixture()

        try {
            fixture.router.onButtonInteraction(fixture.event("radio_countrycodes_next::1"))

            coVerify(exactly = 1) { fixture.responder.deferEdit() }
            val edited = slot<MessageView>()
            coVerify(exactly = 1) { fixture.responder.edit(capture(edited)) }
            assertEquals("Page 2 out of 2", edited.captured.embed?.footer)
            assertTrue(fixture.playerCalls().isEmpty(), "a radio arrow must never reach a player handler")
        } finally {
            fixture.router.close()
        }
    }

    @Test
    fun `Given a country codes page When the next arrow is clicked Then one row carries five controls and a live go-to`() =
        runTest {
            val fixture = RoutingFixture()

            try {
                fixture.router.onButtonInteraction(fixture.event("radio_countrycodes_next::1"))

                val edited = slot<MessageView>()
                coVerify(exactly = 1) { fixture.responder.edit(capture(edited)) }
                val row = edited.captured.rows.single()
                assertEquals(
                    listOf(
                        ComponentId.RADIO_COUNTRYCODES_FIRST,
                        ComponentId.RADIO_COUNTRYCODES_PREVIOUS,
                        ComponentId.RADIO_COUNTRYCODES_GOTO,
                        ComponentId.RADIO_COUNTRYCODES_NEXT,
                        ComponentId.RADIO_COUNTRYCODES_LAST,
                    ),
                    row.buttons.map(ButtonView::componentId),
                    "the deleted page indicator leaves a single five-button row",
                )
                val goto = row.buttons.single { button -> button.componentId == ComponentId.RADIO_COUNTRYCODES_GOTO }
                assertFalse(goto.disabled, "the go-to control is the live modal trigger, not a dead indicator")
                assertEquals("2", goto.payload, "the go-to control carries the freshly reported page count")
            } finally {
                fixture.router.close()
            }
        }

    @Test
    fun `Given the bootstrap radio handlers When every go-to button is clicked Then each id opens its own modal`() =
        runTest {
            val fixture = RoutingFixture()

            try {
                RADIO_GOTO_JUMP_IDS.forEach { id ->
                    fixture.router.onButtonInteraction(
                        fixture.event("${id.value}::3"),
                    )
                }

                val modals = mutableListOf<ModalView>()
                coVerify(exactly = RADIO_GOTO_JUMP_IDS.size) { fixture.responder.showModal(capture(modals)) }
                assertEquals(RADIO_GOTO_JUMP_IDS, modals.map(ModalView::componentId))
                assertEquals(List(RADIO_GOTO_JUMP_IDS.size) { "3" }, modals.map(ModalView::payload))
                coVerify(exactly = 0) { fixture.responder.deferEdit() }
                coVerify(exactly = 0) { fixture.responder.edit(any()) }
                assertTrue(fixture.playerCalls().isEmpty(), "a radio jump must never reach a player handler")
            } finally {
                fixture.router.close()
            }
        }

    @Test
    fun `Given the bootstrap radio handlers When a player button is clicked Then no radio pagination runs`() = runTest {
        val fixture = RoutingFixture()

        try {
            fixture.router.onButtonInteraction(fixture.event("player_pause"))

            assertEquals(listOf(ComponentId.PLAYER_PAUSE), fixture.playerCalls())
            coVerify(exactly = 0) { fixture.responder.deferEdit() }
        } finally {
            fixture.router.close()
        }
    }

    @Test
    fun `Given the bootstrap radio handlers When a go-to button is clicked Then open the page modal`() = runTest {
        val fixture = RoutingFixture()

        try {
            fixture.router.onButtonInteraction(fixture.event("radio_list_goto::2"))

            val modal = slot<ModalView>()
            coVerify(exactly = 1) { fixture.responder.showModal(capture(modal)) }
            assertEquals(ComponentId.RADIO_LIST_GOTO, modal.captured.componentId)
            assertEquals("2", modal.captured.payload)
            coVerify(exactly = 0) { fixture.responder.deferEdit() }
            assertTrue(fixture.playerCalls().isEmpty(), "a radio jump must never reach a player handler")
        } finally {
            fixture.router.close()
        }
    }

    private class RoutingFixture {
        val catalog: RadioCatalogPort = mockk()
        val responder: ComponentResponder = mockk()
        private val localization = GuildLocalizationService(
            getGuildLocaleUseCase = GetGuildLocaleUseCase(EmptyLocaleRepository()),
            catalog = LocalizationCatalog.load(),
        )
        private val handlers = PLAYER_BUTTON_IDS.map { id -> RecordingHandler(id) }
        val router: JdaComponentRouter

        init {
            coEvery { catalog.countryCodes() } returns (1..101).map { index -> "C$index" }
            coJustRun { responder.deferEdit() }
            coJustRun { responder.edit(any()) }
            coJustRun { responder.showModal(any()) }
            router = JdaComponentRouter(
                handlers = handlers + RADIO_COUNTRY_CODES_PAGINATION_IDS.map { id ->
                    RadioCountryCodesPaginationHandler(id, catalog, RadioMessageViewFactory(localization))
                } + RADIO_GOTO_JUMP_IDS.map { id ->
                    RadioGotoButtonHandler(id, RadioMessageViewFactory(localization))
                },
                contextMapper = mapper(),
                responderFactory = { responder },
                scope = CoroutineScope(Dispatchers.Unconfined),
            )
        }

        fun playerCalls(): List<ComponentId> = handlers.filter { it.calls > 0 }.map { it.id }

        fun event(customId: String): ButtonInteractionEvent {
            val message: Message = mockk()
            every { message.embeds } returns listOf(mockk<MessageEmbed>())
            return mockk<ButtonInteractionEvent>().also { event ->
                every { event.componentId } returns customId
                every { event.message } returns message
            }
        }

        private fun mapper(): JdaComponentContextMapper = mockk<JdaComponentContextMapper>().also { mapper ->
            every { mapper.map(any(), any()) } answers {
                val event = firstArg<ButtonInteractionEvent>()
                ComponentContext(
                    componentId = secondArg(),
                    guildId = GuildId(42uL),
                    channelId = ChannelId(2uL),
                    userId = UserId(3uL),
                    payload = ComponentId.payloadFrom(event.componentId),
                )
            }
        }
    }

    private class RecordingHandler(override val id: ComponentId) : ComponentHandler {
        var calls = 0

        override suspend fun handle(context: ComponentContext, responder: ComponentResponder) {
            calls++
        }
    }

    private class EmptyLocaleRepository : LocaleRepository {
        override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = null

        override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
            error("routing tests must not persist")

        override suspend fun removeGuildLocale(guildId: GuildId) =
            error("routing tests must not persist")

        override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
    }
}
