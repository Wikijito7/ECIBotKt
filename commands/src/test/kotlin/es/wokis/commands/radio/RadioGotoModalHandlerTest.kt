package es.wokis.commands.radio

import es.wokis.domain.locale.LocaleCode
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class RadioGotoModalHandlerTest {

    private val catalog: RadioCatalogPort = mockk()
    private val localization = RadioLocalizationFixture()
    private val viewFactory = RadioMessageViewFactory(localization.service)

    @Test
    fun `Given a non go-to id When constructed Then reject the handler`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RadioGotoModalHandler(ComponentId.RADIO_LIST_FIRST, catalog, viewFactory)
        }

        assertTrue(error.message!!.contains("go-to submission"))
    }

    @Test
    fun `Given every page set When its modal handler is built Then expose that routed id`() {
        RadioPageSet.entries.forEach { pageSet ->
            assertEquals(pageSet.goto, RadioGotoModalHandler(pageSet.goto, catalog, viewFactory).id)
        }
    }

    @Test
    fun `Given a valid list page When submitted Then acknowledge by edit and render that page`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_LIST_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_LIST_GOTO, payload = "3", value = "2"), responder)

        coVerifyOrder {
            responder.deferEdit()
            catalog.stationPage(1)
            catalog.stationPage(2)
            responder.edit(any())
        }
        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 3), view.embed?.footer)
        assertEquals(listOf("1", "2", "3", "2", "3"), view.rows.single().buttons.map(ButtonView::payload))
        coVerify(exactly = 0) { responder.showModal(any()) }
    }

    @Test
    fun `Given the first page When submitted Then reuse the probe without a second lookup`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_LIST_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_LIST_GOTO, payload = "3", value = "1"), responder)

        coVerify(exactly = 1) { catalog.stationPage(1) }
        coVerify(exactly = 0) { catalog.stationPage(2) }
        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 1, 3),
            editedView(responder).embed?.footer,
        )
    }

    @Test
    fun `Given a page outside the range When submitted Then edit the out of range error without fetching it`() = runTest {
        givenThreeListPages()
        listOf("0", "-1", "", "not-a-page", "4").forEach { value ->
            val responder = strictComponentResponder()

            handler(ComponentId.RADIO_LIST_GOTO)
                .handle(radioModalContext(ComponentId.RADIO_LIST_GOTO, payload = "3", value = value), responder)

            assertEquals(
                localization.englishFormat(RadioPaginationMessageKeys.RADIO_GOTO_OUT_OF_RANGE, 3),
                editedView(responder).content,
            )
        }

        coVerify(exactly = 0) { catalog.stationPage(0) }
        coVerify(exactly = 0) { catalog.stationPage(4) }
        coVerify(exactly = 5) { catalog.stationPage(1) }
    }

    @Test
    fun `Given a failed first page lookup When submitted Then edit the public lookup error`() = runTest {
        coEvery { catalog.stationPage(any()) } returns null
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_LIST_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_LIST_GOTO, payload = "3", value = "2"), responder)

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
        coVerify(exactly = 0) { catalog.stationPage(2) }
    }

    @Test
    fun `Given a search submission When handled Then repeat the query on the requested page`() = runTest {
        coEvery { catalog.searchByName("Rock", 1) } returns radioPage(1, 3, listOf(radioStation("rock-1")))
        coEvery { catalog.searchByName("Rock", 2) } returns radioPage(2, 3, listOf(radioStation("rock-2")))
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_SEARCH_NAME_GOTO)
            .handle(
                radioModalContext(ComponentId.RADIO_SEARCH_NAME_GOTO, payload = "3::Rock", value = "2"),
                responder,
            )

        coVerify(exactly = 1) { catalog.searchByName("Rock", 2) }
        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 3), view.embed?.footer)
        assertEquals(
            listOf("1::Rock", "2::Rock", "3::Rock", "2::Rock", "3::Rock"),
            view.rows.single().buttons.map(ButtonView::payload),
        )
    }

    @Test
    fun `Given a search submission without a query When handled Then edit the public lookup error`() = runTest {
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_SEARCH_NAME_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_SEARCH_NAME_GOTO, payload = "3", value = "2"), responder)

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
        coVerify(exactly = 0) { catalog.searchByName(any(), any()) }
        coVerify(exactly = 0) { catalog.stationPage(any()) }
    }

    @Test
    fun `Given a valid country code page When submitted Then render its flag page with one pager row`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..250).map { index -> "C$index" }
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_COUNTRYCODES_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_COUNTRYCODES_GOTO, payload = "3", value = "3"), responder)

        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 3, 3), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertEquals(listOf("1", "3", "3", "3", "3"), buttons.map(ButtonView::payload))
        assertTrue(buttons[3].disabled, "the last page disables the next arrow")
        assertTrue(buttons[4].disabled, "the last page disables the last jump")
    }

    @Test
    fun `Given a country code page outside the range When submitted Then edit the out of range error`() = runTest {
        coEvery { catalog.countryCodes() } returns (1..250).map { index -> "C$index" }
        listOf("0", "4").forEach { value ->
            val responder = strictComponentResponder()

            handler(ComponentId.RADIO_COUNTRYCODES_GOTO)
                .handle(radioModalContext(ComponentId.RADIO_COUNTRYCODES_GOTO, payload = "3", value = value), responder)

            assertEquals(
                localization.englishFormat(RadioPaginationMessageKeys.RADIO_GOTO_OUT_OF_RANGE, 3),
                editedView(responder).content,
            )
        }
    }

    @Test
    fun `Given a failed country code lookup When submitted Then edit the public lookup error`() = runTest {
        coEvery { catalog.countryCodes() } returns null
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_COUNTRYCODES_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_COUNTRYCODES_GOTO, payload = "3", value = "2"), responder)

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
    }

    @Test
    fun `Given an empty country code lookup When submitted Then edit the out of range error`() = runTest {
        coEvery { catalog.countryCodes() } returns emptyList()
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_COUNTRYCODES_GOTO)
            .handle(radioModalContext(ComponentId.RADIO_COUNTRYCODES_GOTO, payload = "1", value = "1"), responder)

        assertEquals(
            localization.englishFormat(RadioPaginationMessageKeys.RADIO_GOTO_OUT_OF_RANGE, 1),
            editedView(responder).content,
        )
    }

    @Test
    fun `Given a guild locale When the submission renders Then use that locale`() = runTest {
        val spanish = LocaleCode("es-ES")
        givenThreeListPages()
        val responder = strictComponentResponder()

        handler(ComponentId.RADIO_LIST_GOTO)
            .handle(
                radioModalContext(ComponentId.RADIO_LIST_GOTO, payload = "3", value = "2", guildLocale = spanish),
                responder,
            )

        val view = editedView(responder)
        assertEquals(localization.spanishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 3), view.embed?.footer)
        assertEquals(
            localization.spanish(PlayerMessageKeys.PAGINATED_EMBED_LAST_BUTTON_LABEL),
            view.rows.single().buttons[4].label,
        )
    }

    private fun handler(id: ComponentId) = RadioGotoModalHandler(id, catalog, viewFactory)

    private fun givenThreeListPages() {
        coEvery { catalog.stationPage(any()) } returns null
        coEvery { catalog.stationPage(1) } returns radioPage(1, 3, listOf(radioStation("station-1")))
        coEvery { catalog.stationPage(2) } returns radioPage(2, 3, listOf(radioStation("station-2")))
        coEvery { catalog.stationPage(3) } returns radioPage(3, 3, listOf(radioStation("station-3")))
    }
}
