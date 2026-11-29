package es.wokis.commands.radio

import es.wokis.message.ComponentId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RadioPageSetTest {

    @Test
    fun `Given every page set When inspected Then it declares its own navigation pair and jump trio`() {
        assertEquals(
            listOf(ComponentId.RADIO_LIST_PREVIOUS, ComponentId.RADIO_LIST_NEXT),
            RadioPageSet.LIST.paginationIds,
        )
        assertEquals(
            listOf(ComponentId.RADIO_LIST_FIRST, ComponentId.RADIO_LIST_LAST, ComponentId.RADIO_LIST_GOTO),
            RadioPageSet.LIST.jumpIds,
        )
        assertEquals(
            listOf(ComponentId.RADIO_LIST_FIRST, ComponentId.RADIO_LIST_LAST),
            RadioPageSet.LIST.boundaryIds,
        )
        assertEquals(
            listOf(ComponentId.RADIO_SEARCH_NAME_PREVIOUS, ComponentId.RADIO_SEARCH_NAME_NEXT),
            RadioPageSet.SEARCH_NAME.paginationIds,
        )
        assertEquals(
            listOf(
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_FIRST,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_GOTO,
            ),
            RadioPageSet.SEARCH_COUNTRY_CODE.jumpIds,
        )
        assertEquals(
            listOf(ComponentId.RADIO_COUNTRYCODES_PREVIOUS, ComponentId.RADIO_COUNTRYCODES_NEXT),
            RadioPageSet.COUNTRY_CODES.paginationIds,
        )
        assertEquals(
            listOf(ComponentId.RADIO_COUNTRYCODES_FIRST, ComponentId.RADIO_COUNTRYCODES_LAST),
            RadioPageSet.COUNTRY_CODES.boundaryIds,
        )
    }

    @Test
    fun `Given all page sets When their ids are collected Then every id belongs to exactly one control`() {
        val ids = RadioPageSet.entries.flatMap { pageSet ->
            listOf(pageSet.previous, pageSet.next, pageSet.first, pageSet.last, pageSet.goto)
        }

        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `Given every page set When its action row is built Then it carries five distinct ids in first previous goto next last order`() {
        val expected = mapOf(
            RadioPageSet.LIST to listOf(
                ComponentId.RADIO_LIST_FIRST,
                ComponentId.RADIO_LIST_PREVIOUS,
                ComponentId.RADIO_LIST_GOTO,
                ComponentId.RADIO_LIST_NEXT,
                ComponentId.RADIO_LIST_LAST,
            ),
            RadioPageSet.SEARCH_NAME to listOf(
                ComponentId.RADIO_SEARCH_NAME_FIRST,
                ComponentId.RADIO_SEARCH_NAME_PREVIOUS,
                ComponentId.RADIO_SEARCH_NAME_GOTO,
                ComponentId.RADIO_SEARCH_NAME_NEXT,
                ComponentId.RADIO_SEARCH_NAME_LAST,
            ),
            RadioPageSet.SEARCH_COUNTRY_CODE to listOf(
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_FIRST,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_PREVIOUS,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_GOTO,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_NEXT,
                ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST,
            ),
            RadioPageSet.COUNTRY_CODES to listOf(
                ComponentId.RADIO_COUNTRYCODES_FIRST,
                ComponentId.RADIO_COUNTRYCODES_PREVIOUS,
                ComponentId.RADIO_COUNTRYCODES_GOTO,
                ComponentId.RADIO_COUNTRYCODES_NEXT,
                ComponentId.RADIO_COUNTRYCODES_LAST,
            ),
        )

        assertEquals(RadioPageSet.entries.toSet(), expected.keys)
        expected.forEach { (pageSet, row) ->
            assertEquals(row, listOf(pageSet.first, pageSet.previous, pageSet.goto, pageSet.next, pageSet.last))
            assertEquals(5, row.toSet().size, "$pageSet must not reuse an id inside its single row")
        }
    }

    @Test
    fun `Given the jump and pagination ids When combined Then they cover exactly the single row of their page set`() {
        RadioPageSet.entries.forEach { pageSet ->
            val row = listOf(pageSet.first, pageSet.previous, pageSet.goto, pageSet.next, pageSet.last)

            assertEquals(row.toSet(), (pageSet.jumpIds + pageSet.paginationIds).toSet())
            assertEquals(5, (pageSet.jumpIds + pageSet.paginationIds).size)
        }
    }

    @Test
    fun `Given an id When resolved Then every lookup returns only its own page set`() {
        assertEquals(RadioPageSet.LIST, RadioPageSet.forPrevious(ComponentId.RADIO_LIST_PREVIOUS))
        assertEquals(RadioPageSet.LIST, RadioPageSet.forNext(ComponentId.RADIO_LIST_NEXT))
        assertEquals(RadioPageSet.SEARCH_NAME, RadioPageSet.forFirst(ComponentId.RADIO_SEARCH_NAME_FIRST))
        assertEquals(RadioPageSet.SEARCH_COUNTRY_CODE, RadioPageSet.forLast(ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST))
        assertEquals(RadioPageSet.COUNTRY_CODES, RadioPageSet.forGoto(ComponentId.RADIO_COUNTRYCODES_GOTO))
        assertNull(RadioPageSet.forPrevious(ComponentId.RADIO_LIST_NEXT))
        assertNull(RadioPageSet.forNext(ComponentId.RADIO_LIST_PREVIOUS))
        assertNull(RadioPageSet.forFirst(ComponentId.RADIO_LIST_LAST))
        assertNull(RadioPageSet.forLast(ComponentId.RADIO_LIST_FIRST))
        assertNull(RadioPageSet.forGoto(ComponentId.QUEUE_NEXT))
    }

    @Test
    fun `Given a last payload When decoded Then clamp it into the freshly reported page count`() {
        assertEquals(3, radioBoundaryTarget(first = false, payload = "9", pageCount = 3))
        assertEquals(2, radioBoundaryTarget(first = false, payload = "2", pageCount = 3))
        assertEquals(3, radioBoundaryTarget(first = false, payload = null, pageCount = 3))
        assertEquals(3, radioBoundaryTarget(first = false, payload = "not-a-page", pageCount = 3))
        assertEquals(3, radioBoundaryTarget(first = false, payload = "0", pageCount = 3))
    }

    @Test
    fun `Given a first click When decoded Then always target the first page`() {
        assertEquals(1, radioBoundaryTarget(first = true, payload = "3", pageCount = 3))
        assertEquals(1, radioBoundaryTarget(first = true, payload = null, pageCount = 3))
        assertEquals(1, radioBoundaryTarget(first = true, payload = "9", pageCount = 3))
    }

    @Test
    fun `Given a malformed page count When clamping Then never leave the first page`() {
        assertEquals(1, coerceRadioPage(page = 5, pageCount = 0))
        assertEquals(1, coerceRadioPage(page = 1, pageCount = -4))
        assertEquals(1, coerceRadioPage(page = 0, pageCount = 3))
        assertEquals(2, coerceRadioPage(page = 2, pageCount = 3))
        assertEquals(3, coerceRadioPage(page = 7, pageCount = 3))
    }
}
