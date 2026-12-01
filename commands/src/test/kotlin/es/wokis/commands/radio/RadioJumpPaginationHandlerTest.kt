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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class RadioJumpPaginationHandlerTest {

    private val catalog: RadioCatalogPort = mockk()
    private val localization = RadioLocalizationFixture()
    private val viewFactory = RadioMessageViewFactory(localization.service)

    @Test
    fun `Given a non boundary id When constructed Then reject the handler`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RadioJumpPaginationHandler(ComponentId.RADIO_LIST_NEXT, catalog, viewFactory)
        }

        assertTrue(error.message!!.contains("first/last ids of its page set"))
    }

    @Test
    fun `Given an id of another page set When constructed for a search Then reject the handler`() {
        assertFailsWith<IllegalArgumentException> {
            RadioJumpPaginationHandler(ComponentId.RADIO_LIST_FIRST, catalog, viewFactory, RadioSearchKind.NAME)
        }
    }

    @Test
    fun `Given a jump handler When inspected Then expose the routed id`() {
        assertEquals(ComponentId.RADIO_LIST_FIRST, listFirstHandler().id)
        assertEquals(ComponentId.RADIO_LIST_LAST, listLastHandler().id)
        assertEquals(ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST, searchCountryCodeLastHandler().id)
    }

    @Test
    fun `Given a stale last payload past the range When handled Then clamp it to the last page`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        listLastHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_LAST, payload = "9"), responder)

        coVerify(exactly = 1) { catalog.stationPage(9) }
        coVerify(exactly = 1) { catalog.stationPage(1) }
        coVerify(exactly = 1) { catalog.stationPage(3) }
        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 3, 3), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertEquals(listOf("1", "3", "3", "3", "3"), buttons.map(ButtonView::payload))
        assertTrue(buttons[3].disabled, "the last page disables the next arrow")
        assertTrue(buttons[4].disabled, "the last page disables the last jump")
    }

    @Test
    fun `Given a last click without a payload When handled Then fall back to the last page`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        listLastHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_LAST, payload = null), responder)

        coVerify(exactly = 1) { catalog.stationPage(1) }
        coVerify(exactly = 1) { catalog.stationPage(3) }
        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 3, 3),
            editedView(responder).embed?.footer,
        )
    }

    @Test
    fun `Given a malformed last payload When handled Then fall back to the last page`() = runTest {
        givenThreeListPages()
        listOf("", "not-a-page", "0").forEach { payload ->
            val responder = strictComponentResponder()

            listLastHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_LAST, payload = payload), responder)

            assertEquals(
                localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 3, 3),
                editedView(responder).embed?.footer,
            )
        }

        coVerify(exactly = 3) { catalog.stationPage(1) }
        coVerify(exactly = 3) { catalog.stationPage(3) }
    }

    @Test
    fun `Given a last click already on the last page When handled Then reuse the probe without refetching`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        listLastHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_LAST, payload = "3"), responder)

        coVerify(exactly = 1) { catalog.stationPage(3) }
        coVerify(exactly = 0) { catalog.stationPage(1) }
        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 3, 3),
            editedView(responder).embed?.footer,
        )
    }

    @Test
    fun `Given a first click with its page one payload When handled Then render page one without refetching`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        listFirstHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_FIRST, payload = "1"), responder)

        coVerify(exactly = 1) { catalog.stationPage(1) }
        coVerify(exactly = 0) { catalog.stationPage(2) }
        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 1, 3), view.embed?.footer)
        val buttons = view.rows.single().buttons
        assertEquals(listOf("1", "1", "3", "1", "3"), buttons.map(ButtonView::payload))
        assertTrue(buttons[0].disabled, "the first page disables the first jump")
        assertTrue(buttons[1].disabled, "the first page disables the previous arrow")
        assertFalse(buttons[4].disabled)
    }

    @Test
    fun `Given a first click without a payload When handled Then fall back to the first page`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        listFirstHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_FIRST, payload = null), responder)

        coVerify(exactly = 1) { catalog.stationPage(1) }
        assertEquals(
            localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 1, 3),
            editedView(responder).embed?.footer,
        )
    }

    @Test
    fun `Given a stale search last payload When handled Then repeat the query and clamp to the last page`() = runTest {
        coEvery { catalog.searchByName(any(), any()) } returns null
        coEvery { catalog.searchByName("Rock", 1) } returns radioPage(1, 2, listOf(radioStation("rock-1")))
        coEvery { catalog.searchByName("Rock", 2) } returns radioPage(2, 2, listOf(radioStation("rock-2")))
        val responder = strictComponentResponder()

        searchNameLastHandler().handle(
            radioComponentContext(ComponentId.RADIO_SEARCH_NAME_LAST, payload = "9::Rock"),
            responder,
        )

        coVerify(exactly = 1) { catalog.searchByName("Rock", 9) }
        coVerify(exactly = 1) { catalog.searchByName("Rock", 2) }
        val view = editedView(responder)
        assertEquals(localization.englishFormat(PlayerMessageKeys.PAGINATED_EMBED_FOOTER, 2, 2), view.embed?.footer)
        assertEquals(
            listOf("1::Rock", "2::Rock", "2::Rock", "2::Rock", "2::Rock"),
            view.rows.single().buttons.map(ButtonView::payload),
        )
    }

    @Test
    fun `Given a search jump without a query When handled Then edit the public lookup error`() = runTest {
        val responder = strictComponentResponder()

        searchNameLastHandler().handle(
            radioComponentContext(ComponentId.RADIO_SEARCH_NAME_LAST, payload = "3"),
            responder,
        )

        assertEquals(
            localization.english(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR),
            editedView(responder).content,
        )
        coVerify(exactly = 0) { catalog.searchByName(any(), any()) }
    }

    @Test
    fun `Given a failed catalog When jumped Then edit the empty first page`() = runTest {
        coEvery { catalog.stationPage(any()) } returns null
        val responder = strictComponentResponder()

        listLastHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_LAST, payload = "5"), responder)

        val view = editedView(responder)
        assertTrue(requireNotNull(view.embed).fields.isEmpty())
        assertTrue(view.rows.isEmpty())
    }

    @Test
    fun `Given a jump click When handled Then defer the edit before the catalog lookup`() = runTest {
        givenThreeListPages()
        val responder = strictComponentResponder()

        listLastHandler().handle(radioComponentContext(ComponentId.RADIO_LIST_LAST, payload = "3"), responder)

        coVerifyOrder {
            responder.deferEdit()
            catalog.stationPage(3)
            responder.edit(any())
        }
    }

    private fun listFirstHandler() =
        RadioJumpPaginationHandler(ComponentId.RADIO_LIST_FIRST, catalog, viewFactory)

    private fun listLastHandler() =
        RadioJumpPaginationHandler(ComponentId.RADIO_LIST_LAST, catalog, viewFactory)

    private fun searchNameLastHandler() =
        RadioJumpPaginationHandler(ComponentId.RADIO_SEARCH_NAME_LAST, catalog, viewFactory, RadioSearchKind.NAME)

    private fun searchCountryCodeLastHandler() = RadioJumpPaginationHandler(
        ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST,
        catalog,
        viewFactory,
        RadioSearchKind.COUNTRY_CODE,
    )

    private fun givenThreeListPages() {
        coEvery { catalog.stationPage(any()) } returns null
        coEvery { catalog.stationPage(1) } returns radioPage(1, 3, listOf(radioStation("station-1")))
        coEvery { catalog.stationPage(2) } returns radioPage(2, 3, listOf(radioStation("station-2")))
        coEvery { catalog.stationPage(3) } returns radioPage(3, 3, listOf(radioStation("station-3")))
    }
}
