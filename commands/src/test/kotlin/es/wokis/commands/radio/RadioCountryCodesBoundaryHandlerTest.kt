package es.wokis.commands.radio

import es.wokis.localization.PlayerMessageKeys
import es.wokis.localization.RadioPaginationMessageKeys
import es.wokis.message.ButtonView
import es.wokis.message.ComponentId
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class RadioCountryCodesBoundaryHandlerTest {

    private val catalog: RadioCatalogPort = mockk()
    private val localization = RadioLocalizationFixture()
    private val viewFactory = RadioMessageViewFactory(localization.service)

    @Test
    fun `Given a non country code id When constructed Then reject the handler`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RadioCountryCodesBoundaryHandler(ComponentId.RADIO_LIST_FIRST, catalog, viewFactory)
        }

        assertTrue(error.message!!.contains("country-code first/last ids"))
    }

    @Test
    fun `Given a boundary handler When inspected Then expose the routed id`() {
        assertEquals(ComponentId.RADIO_COUNTRYCODES_FIRST, firstHandler().id)
        assertEquals(ComponentId.RADIO_COUNTRYCODES_LAST, lastHandler().id)
    }

    @Test
    fun `Given a first click When handled Then render the first page`() = runTest {
        givenTwoCountryCodePages()
        val responder = strictComponentResponder()

        firstHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_FIRST, payload = "1"), responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 1, 2), view.embed?.footer)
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
        assertEquals(listOf("1", "1", "2", "1", "2"), buttons.map(ButtonView::payload))
        assertTrue(buttons[0].disabled, "the first page disables the first jump")
        assertTrue(buttons[1].disabled, "the first page disables the previous arrow")
        assertFalse(buttons[2].disabled, "the go-to button is always clickable")
        assertFalse(buttons[3].disabled)
        assertFalse(buttons[4].disabled)
    }

    @Test
    fun `Given a last click with its page payload When handled Then render the last page`() = runTest {
        givenTwoCountryCodePages()
        val responder = strictComponentResponder()

        lastHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_LAST, payload = "2"), responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 2), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertEquals(listOf("1", "2", "2", "2", "2"), buttons.map(ButtonView::payload))
        assertFalse(buttons[0].disabled)
        assertFalse(buttons[1].disabled)
        assertTrue(buttons[3].disabled, "the last page disables the next arrow")
        assertTrue(buttons[4].disabled, "the last page disables the last jump")
    }

    @Test
    fun `Given a last click without a payload When handled Then fall back to the last page`() = runTest {
        givenTwoCountryCodePages()
        val responder = strictComponentResponder()

        lastHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_LAST, payload = null), responder)

        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 2),
            editedView(responder).embed?.footer,
        )
    }

    @Test
    fun `Given a stale last payload past the range When handled Then clamp it to the last page`() = runTest {
        givenTwoCountryCodePages()
        val responder = strictComponentResponder()

        lastHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_LAST, payload = "99"), responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 2), view.embed?.footer)
        assertTrue(view.rows.single().buttons[4].disabled, "the last page disables the last jump")
    }

    @Test
    fun `Given a malformed last payload When handled Then fall back to the last page`() = runTest {
        givenTwoCountryCodePages()
        listOf("", "not-a-page", "0").forEach { payload ->
            val responder = strictComponentResponder()

            lastHandler().handle(
                radioComponentContext(ComponentId.RADIO_COUNTRYCODES_LAST, payload = payload),
                responder,
            )

            assertEquals(
                localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 2),
                editedView(responder).embed?.footer,
            )
        }
    }

    @Test
    fun `Given a single page When first or last is clicked Then render it without arrows`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..100).map { index -> "C$index" }
        val responder = strictComponentResponder()

        lastHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_LAST, payload = "1"), responder)

        val view = editedView(responder)
        assertNull(view.embed?.footer)
        assertTrue(view.rows.isEmpty())
    }

    @Test
    fun `Given a failed lookup When clicked Then edit the public lookup error`() = runTest {
        coEvery { catalog.countryCodes() } returns null
        val responder = strictComponentResponder()

        lastHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_LAST, payload = "2"), responder)

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
    }

    @Test
    fun `Given an empty lookup When clicked Then edit the out of range error`() = runTest {
        coEvery { catalog.countryCodes() } returns emptyList()
        val responder = strictComponentResponder()

        firstHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_FIRST, payload = "1"), responder)

        assertEquals(
            localization.englishFormat(RadioPaginationMessageKeys.RADIO_GOTO_OUT_OF_RANGE, 1),
            editedView(responder).content,
        )
    }

    @Test
    fun `Given a boundary click When handled Then defer the edit before rendering the page`() = runTest {
        givenTwoCountryCodePages()
        val responder = strictComponentResponder()

        firstHandler().handle(radioComponentContext(ComponentId.RADIO_COUNTRYCODES_FIRST, payload = "1"), responder)

        coVerifyOrder {
            responder.deferEdit()
            responder.edit(any())
        }
    }

    private fun firstHandler() =
        RadioCountryCodesBoundaryHandler(ComponentId.RADIO_COUNTRYCODES_FIRST, catalog, viewFactory)

    private fun lastHandler() =
        RadioCountryCodesBoundaryHandler(ComponentId.RADIO_COUNTRYCODES_LAST, catalog, viewFactory)

    private fun givenTwoCountryCodePages() {
        coEvery { catalog.countryCodes() } returns (1..150).map { index -> "C$index" }
    }
}
