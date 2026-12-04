package es.wokis.commands.radio

import es.wokis.localization.PlayerMessageKeys
import es.wokis.localization.RadioPaginationMessageKeys
import es.wokis.message.ButtonView
import es.wokis.message.ComponentId
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class RadioCountryCodesPaginationHandlerTest {

    private val catalog: RadioCatalogPort = mockk()
    private val localization = RadioLocalizationFixture()
    private val viewFactory = RadioMessageViewFactory(localization.service)

    @Test
    fun `Given a non country code id When constructed Then reject the handler`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RadioCountryCodesPaginationHandler(ComponentId.RADIO_LIST_NEXT, catalog, viewFactory)
        }

        assertTrue(error.message!!.contains("country-code previous/next"))
    }

    @Test
    fun `Given a pagination handler When inspected Then expose the routed id`() {
        assertEquals(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, previousHandler().id)
        assertEquals(ComponentId.RADIO_COUNTRYCODES_NEXT, nextHandler().id)
    }

    @Test
    fun `Given more than one page When moving forward Then render the last page with both arrows`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..101).map { index -> "C$index" }
        val responder = strictComponentResponder()

        nextHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_NEXT, payload = "1"), responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 2), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertEquals(
            listOf(
                ComponentId.RADIO_COUNTRYCODES_FIRST,
                ComponentId.RADIO_COUNTRYCODES_PREVIOUS,
                ComponentId.RADIO_COUNTRYCODES_GOTO,
                ComponentId.RADIO_COUNTRYCODES_NEXT,
                ComponentId.RADIO_COUNTRYCODES_LAST,
            ),
            buttons.map(ButtonView::componentId),
            "one row holds first, previous, go-to, next and last",
        )
        assertEquals(listOf("1", "2", "2", "2", "2"), buttons.map(ButtonView::payload))
        assertFalse(buttons[0].disabled)
        assertFalse(buttons[1].disabled)
        assertFalse(buttons[2].disabled, "the go-to button is always clickable")
        assertTrue(buttons[3].disabled, "the last page disables the next arrow")
        assertTrue(buttons[4].disabled, "the last page disables the last jump")
    }

    @Test
    fun `Given the last page When moving back Then render the first page and disable the previous arrow`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..101).map { index -> "C$index" }
        val responder = strictComponentResponder()

        val click = radioComponentContext(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, payload = "2")
        previousHandler().handle(click, responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 1, 2), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertTrue(buttons[0].disabled, "the first page disables the first jump")
        assertTrue(buttons[1].disabled, "the first page disables the previous arrow")
        assertFalse(buttons[4].disabled)
    }

    @Test
    fun `Given a page beyond the bounds When moving forward Then clamp to the last page`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..250).map { index -> "C$index" }
        val responder = strictComponentResponder()

        nextHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_NEXT, payload = "3"), responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 3, 3), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertTrue(buttons[3].disabled, "the last page disables the next arrow")
        assertTrue(buttons[4].disabled, "the last page disables the last jump")
    }

    @Test
    fun `Given a first page previous click When handled Then clamp to the first page`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..101).map { index -> "C$index" }
        val responder = strictComponentResponder()

        val click = radioComponentContext(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, payload = "1")
        previousHandler().handle(click, responder)

        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 1, 2),
            editedView(responder).embed?.footer,
        )
    }

    @Test
    fun `Given a single page When moving forward Then keep Kord's page without arrows`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..100).map { index -> "C$index" }
        val responder = strictComponentResponder()

        nextHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_NEXT, payload = "1"), responder)

        val view = editedView(responder)
        assertNull(view.embed?.footer)
        assertTrue(view.rows.isEmpty())
    }

    @Test
    fun `Given a failed lookup When clicked Then edit the public lookup error`() = runTest {
        coEvery { catalog.countryCodes() } returns null
        val responder = strictComponentResponder()

        nextHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_NEXT, payload = "1"), responder)

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
        coVerify(exactly = 0) { responder.showModal(any()) }
    }

    @Test
    fun `Given an empty lookup When clicked Then edit the out of range error`() = runTest {
        coEvery { catalog.countryCodes() } returns emptyList()
        val responder = strictComponentResponder()

        val click = radioComponentContext(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, payload = "2")
        previousHandler().handle(click, responder)

        assertEquals(
            localization.englishFormat(RadioPaginationMessageKeys.RADIO_GOTO_OUT_OF_RANGE, 1),
            editedView(responder).content,
        )
        coVerify(exactly = 0) { responder.showModal(any()) }
    }

    @Test
    fun `Given a pagination click When handled Then acknowledge by edit before editing the page`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..101).map { index -> "C$index" }
        val responder = strictComponentResponder()

        nextHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_NEXT, payload = "1"), responder)

        coVerifyOrder {
            responder.deferEdit()
            responder.edit(any())
        }
    }

    private fun nextHandler() = RadioCountryCodesPaginationHandler(
        ComponentId.RADIO_COUNTRYCODES_NEXT,
        catalog,
        viewFactory,
    )

    private fun previousHandler() =
        RadioCountryCodesPaginationHandler(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, catalog, viewFactory)
}
