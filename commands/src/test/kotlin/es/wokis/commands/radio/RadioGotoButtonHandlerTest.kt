package es.wokis.commands.radio

import es.wokis.domain.locale.LocaleCode
import es.wokis.localization.PlayerMessageKeys
import es.wokis.localization.RadioPaginationMessageKeys
import es.wokis.message.ComponentId
import io.mockk.coVerify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class RadioGotoButtonHandlerTest {

    private val localization = RadioLocalizationFixture()
    private val viewFactory = RadioMessageViewFactory(localization.service)

    @Test
    fun `Given a non go-to id When constructed Then reject the handler`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RadioGotoButtonHandler(ComponentId.RADIO_LIST_FIRST, viewFactory)
        }

        assertTrue(error.message!!.contains("go-to ids"))
    }

    @Test
    fun `Given every page set When its go-to handler is built Then expose that routed id`() {
        RadioPageSet.entries.forEach { pageSet ->
            assertEquals(pageSet.goto, RadioGotoButtonHandler(pageSet.goto, viewFactory).id)
        }
    }

    @Test
    fun `Given a go-to click with a page count When handled Then open the modal without acknowledging by edit`() = runTest {
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_LIST_GOTO)
            .handle(radioComponentContext(ComponentId.RADIO_LIST_GOTO, payload = "3"), responder)

        val modal = shownModal(responder)
        assertEquals(ComponentId.RADIO_LIST_GOTO, modal.componentId)
        assertEquals(localization.english(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_TITLE), modal.title)
        assertEquals(localization.english(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_LABEL), modal.label)
        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_PLACEHOLDER, 3),
            modal.placeholder,
        )
        assertEquals(1, modal.maxLength)
        assertEquals("3", modal.payload)
        coVerify(exactly = 0) { responder.deferEdit() }
        coVerify(exactly = 0) { responder.edit(any()) }
    }

    @Test
    fun `Given a search go-to click When handled Then carry the query on the modal payload`() = runTest {
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_SEARCH_NAME_GOTO)
            .handle(radioComponentContext(ComponentId.RADIO_SEARCH_NAME_GOTO, payload = "12::Rock"), responder)

        val modal = shownModal(responder)
        assertEquals("12::Rock", modal.payload)
        assertEquals(2, modal.maxLength, "the input accepts as many digits as the page count needs")
        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_PLACEHOLDER, 12),
            modal.placeholder,
        )
    }

    @Test
    fun `Given a payload-less stale go-to click When handled Then edit the public lookup error`() = runTest {
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_COUNTRYCODES_GOTO)
            .handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_GOTO, payload = null), responder)

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
        coVerify(exactly = 0) { responder.showModal(any()) }
        coVerify(exactly = 0) { responder.deferEdit() }
    }

    @Test
    fun `Given a malformed page count payload When handled Then edit the public lookup error`() = runTest {
        listOf("", "not-a-page", "0", "-2").forEach { payload ->
            val responder = strictComponentResponder()

            handler(ComponentId.RADIO_LIST_GOTO)
                .handle(radioComponentContext(ComponentId.RADIO_LIST_GOTO, payload = payload), responder)

            assertEquals(
                localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
                editedView(responder).content,
            )
            coVerify(exactly = 0) { responder.showModal(any()) }
        }
    }

    @Test
    fun `Given a guild locale When the modal opens Then use that locale`() = runTest {
        val spanish = LocaleCode("es-ES")
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_LIST_GOTO)
            .handle(radioComponentContext(ComponentId.RADIO_LIST_GOTO, payload = "3", guildLocale = spanish), responder)

        val modal = shownModal(responder)
        assertEquals(localization.spanish(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_TITLE), modal.title)
        assertEquals(
            localization.spanishFormat(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_PLACEHOLDER, 3),
            modal.placeholder,
        )
    }

    private fun handler(id: ComponentId) = RadioGotoButtonHandler(id, viewFactory)
}
