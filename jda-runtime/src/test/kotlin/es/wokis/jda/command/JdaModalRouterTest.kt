package es.wokis.jda.command

import es.wokis.commands.neutral.ComponentContext
import es.wokis.commands.neutral.ModalContext
import es.wokis.commands.neutral.ModalHandler
import es.wokis.commands.neutral.ModalSubmitResponder
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.UserId
import es.wokis.message.ComponentId
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class JdaModalRouterTest {

    private val mapper: JdaModalContextMapper = mockk()
    private val responder: ModalSubmitResponder = mockk()
    private val context = ModalContext(
        interaction = ComponentContext(
            componentId = ComponentId.RADIO_LIST_GOTO,
            guildId = null,
            channelId = ChannelId(2uL),
            userId = UserId(3uL),
            payload = "5",
        ),
        value = "3",
    )

    @Test
    fun `Given a go-to modal id carrying a payload When submitted Then route it once to its handler`() {
        val handler = RecordingModalHandler(ComponentId.RADIO_LIST_GOTO)
        val created = mutableListOf<ModalInteractionEvent>()
        val router = router(listOf(handler), created)
        val event = event("radio_list_goto::5")

        try {
            router.onModalInteraction(event)

            assertEquals(1, handler.calls)
            assertEquals(listOf(event), created)
            verify(exactly = 1) { mapper.map(event, ComponentId.RADIO_LIST_GOTO) }
        } finally {
            router.close()
        }
    }

    @Test
    fun `Given a bare go-to modal id When submitted Then route it once to its handler`() {
        val handler = RecordingModalHandler(ComponentId.RADIO_LIST_GOTO)
        val router = router(listOf(handler))
        val event = event("radio_list_goto")

        try {
            router.onModalInteraction(event)

            assertEquals(1, handler.calls)
            verify(exactly = 1) { mapper.map(event, ComponentId.RADIO_LIST_GOTO) }
        } finally {
            router.close()
        }
    }

    @Test
    fun `Given an unknown modal id When submitted Then ignore it without acknowledging`() {
        val handler = RecordingModalHandler(ComponentId.RADIO_LIST_GOTO)
        val created = mutableListOf<ModalInteractionEvent>()
        val router = router(listOf(handler), created)
        val event = event("playlist_unknown::5")

        try {
            router.onModalInteraction(event)

            assertEquals(0, handler.calls)
            assertEquals(0, created.size)
            verify(exactly = 0) { mapper.map(any(), any()) }
        } finally {
            router.close()
        }
    }

    @Test
    fun `Given a known modal id without a handler When submitted Then ignore it without acknowledging`() {
        val handler = RecordingModalHandler(ComponentId.RADIO_SEARCH_NAME_GOTO)
        val created = mutableListOf<ModalInteractionEvent>()
        val router = router(listOf(handler), created)

        try {
            router.onModalInteraction(event("radio_list_goto::5"))

            assertEquals(0, handler.calls)
            assertEquals(0, created.size)
            verify(exactly = 0) { mapper.map(any(), any()) }
        } finally {
            router.close()
        }
    }

    @Test
    fun `Given a throwing modal handler When submitted Then contain the failure and keep routing`() {
        val failing = RecordingModalHandler(ComponentId.RADIO_LIST_GOTO) {
            throw IllegalStateException("boom")
        }
        val surviving = RecordingModalHandler(ComponentId.RADIO_SEARCH_NAME_GOTO)
        val router = router(listOf(failing, surviving))

        try {
            router.onModalInteraction(event("radio_list_goto::5"))
            router.onModalInteraction(event("radio_search_name_goto::5"))

            assertEquals(1, failing.calls)
            assertEquals(1, surviving.calls)
        } finally {
            router.close()
        }
    }

    @Test
    fun `Given duplicate modal handler ids When constructing the router Then reject the configuration`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            JdaModalRouter(
                handlers = listOf(
                    RecordingModalHandler(ComponentId.RADIO_LIST_GOTO),
                    RecordingModalHandler(ComponentId.RADIO_LIST_GOTO),
                ),
                contextMapper = mapper,
                responderFactory = { responder },
                scope = CoroutineScope(Dispatchers.Unconfined),
            )
        }

        assertEquals("Modal handler ids must be unique", error.message)
    }

    private fun router(
        handlers: List<ModalHandler>,
        created: MutableList<ModalInteractionEvent> = mutableListOf(),
    ): JdaModalRouter {
        every { mapper.map(any(), any()) } returns context
        return JdaModalRouter(
            handlers = handlers,
            contextMapper = mapper,
            responderFactory = { event ->
                created += event
                responder
            },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
    }

    private fun event(modalId: String): ModalInteractionEvent {
        val event = mockk<ModalInteractionEvent>()
        every { event.modalId } returns modalId
        return event
    }

    private class RecordingModalHandler(
        override val id: ComponentId,
        private val onHandle: suspend () -> Unit = {},
    ) : ModalHandler {
        var calls = 0

        override suspend fun handle(context: ModalContext, responder: ModalSubmitResponder) {
            calls++
            onHandle()
        }
    }
}
