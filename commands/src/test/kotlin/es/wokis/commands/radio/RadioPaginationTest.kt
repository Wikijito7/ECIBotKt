package es.wokis.commands.radio

import es.wokis.message.ComponentId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val COLUMN_SEPARATOR = "\u2800\u2800\n"

class RadioPaginationTest {

    @Test
    fun `Given an empty station list When rendered into columns Then there is no column`() {
        assertEquals(emptyList<String>(), radioColumns(emptyList()))
    }

    @Test
    fun `Given one station When rendered into columns Then it forms a single column`() {
        assertEquals(listOf("Rock FM"), radioColumns(listOf(radioStation("Rock FM"))))
    }

    @Test
    fun `Given six stations When rendered into columns Then pack them into two balanced three-name columns`() {
        val stations = (1..6).map { index -> radioStation("station-$index") }

        val columns = radioColumns(stations)

        assertEquals(
            listOf(
                "station-1\u2800\u2800\nstation-2\u2800\u2800\nstation-3",
                "station-4\u2800\u2800\nstation-5\u2800\u2800\nstation-6",
            ),
            columns,
        )
    }

    @Test
    fun `Given a station name of the whole limit When rendered Then truncate it to thirty-eight characters and an ellipsis`() {
        val columns = radioColumns(listOf(radioStation("x".repeat(40))))

        assertEquals(listOf("x".repeat(38) + "…"), columns)
        assertEquals(39, columns.single().length)
    }

    @Test
    fun `Given a name shorter than the limit When rendered Then keep it untouched`() {
        val name = "y".repeat(39)

        assertEquals(listOf(name), radioColumns(listOf(radioStation(name))))
    }

    @Test
    fun `Given a name starting with Kord's marker characters When rendered Then escape only the leading marker`() {
        val stations = listOf(
            radioStation("#one"),
            radioStation("*two"),
            radioStation("-three"),
            radioStation("mid-dle"),
        )

        assertEquals(
            listOf("\\#one\u2800\u2800\n\\*two", "\\-three\u2800\u2800\nmid-dle"),
            radioColumns(stations),
        )
    }

    @Test
    fun `Given a column that would pass the field limit When rendered Then stop early and flow the remainder into the second column`() {
        fun longName(index: Int): String = "L%02d".format(index) + "x".repeat(36)
        val stations = (0..27).map { index -> radioStation(longName(index)) } +
            (28..48).map { index -> radioStation("s%02d".format(index)) }

        val columns = radioColumns(stations)

        val firstColumnNames = columns[0].split(COLUMN_SEPARATOR)
        val secondColumnNames = columns[1].split(COLUMN_SEPARATOR)
        assertEquals(2, columns.size)
        assertEquals(24, firstColumnNames.size, "the first column stops before the limit")
        assertEquals(longName(23), firstColumnNames.last())
        val clippedIntoFirstColumn = firstColumnNames.contains(longName(24))
        assertFalse(clippedIntoFirstColumn, "the dropped name must not be clipped into the first column")
        assertEquals(25, secondColumnNames.size, "every name the first column left behind fits in the second one")
        assertEquals(longName(24), secondColumnNames.first())
        assertEquals("s48", secondColumnNames.last())
        assertTrue(columns.all { column -> column.length <= 1024 }, "every column stays inside the field limit")
    }

    @Test
    fun `Given more names than both columns can hold When rendered Then clip the trailing names from both columns`() {
        fun name(index: Int): String = "S%02d".format(index) + "y".repeat(36)
        val stations = (0..59).map { index -> radioStation(name(index)) }

        val columns = radioColumns(stations)

        assertEquals(2, columns.size)
        columns.forEach { column ->
            assertEquals(24, column.split(COLUMN_SEPARATOR).size)
            assertEquals(1005, column.length)
        }
        assertEquals(name(47), columns[1].split(COLUMN_SEPARATOR).last())
        val trailingNameRendered = columns[1].contains(name(48))
        assertFalse(trailingNameRendered, "names past the second column capacity are dropped")
    }

    @Test
    fun `Given a plain list page When encoded Then carry only the page`() {
        assertEquals("2", radioPagePayload(page = 2, query = null))
        assertEquals("2", radioPagePayload(page = 2, query = ""))
    }

    @Test
    fun `Given a search page When encoded Then carry the page and the query`() {
        assertEquals("2::Rock", radioPagePayload(page = 2, query = "Rock"))
        assertEquals("2::Rock::Live", radioPagePayload(page = 2, query = "Rock::Live"))
    }

    @Test
    fun `Given a payload When the page is decoded Then accept only a positive page number`() {
        assertEquals(1, radioPageFromPayload(null))
        assertEquals(1, radioPageFromPayload(""))
        assertEquals(1, radioPageFromPayload("0"))
        assertEquals(1, radioPageFromPayload("-3"))
        assertEquals(1, radioPageFromPayload("second"))
        assertEquals(2, radioPageFromPayload("2"))
        assertEquals(12, radioPageFromPayload("12::Rock"))
    }

    @Test
    fun `Given a payload When the search query is decoded Then keep everything after the separator`() {
        assertNull(radioQueryFromPayload(null))
        assertNull(radioQueryFromPayload(""))
        assertNull(radioQueryFromPayload("2"))
        assertNull(radioQueryFromPayload("2::"))
        assertEquals("Rock", radioQueryFromPayload("2::Rock"))
        assertEquals("Rock::Live", radioQueryFromPayload("2::Rock::Live"))
        assertEquals("Rock FM ", radioQueryFromPayload("1::Rock FM "))
    }

    @Test
    fun `Given a country code list When paged Then chunk it into Kord's hundred per page`() {
        assertEquals(emptyList<List<String>>(), radioCountryCodePages(emptyList()))
        assertEquals(1, radioCountryCodePages((1..100).map { "C$it" }).size)
        assertEquals(listOf(100, 1), radioCountryCodePages((1..101).map { "C$it" }).map { it.size })
    }

    @Test
    fun `Given a page When moving forward or back Then clamp at the first page`() {
        assertEquals(2, adjacentRadioPage(currentPage = 1, forward = true))
        assertEquals(1, adjacentRadioPage(currentPage = 1, forward = false))
        assertEquals(3, adjacentRadioPage(currentPage = 2, forward = true))
        assertEquals(1, adjacentRadioPage(currentPage = 2, forward = false))
    }

    @Test
    fun `Given the search kinds When inspected Then each owns its option and its id pair`() {
        assertEquals("name", RadioSearchKind.NAME.optionName)
        assertEquals(ComponentId.RADIO_SEARCH_NAME_PREVIOUS, RadioSearchKind.NAME.previousButton)
        assertEquals(ComponentId.RADIO_SEARCH_NAME_NEXT, RadioSearchKind.NAME.nextButton)
        assertEquals("countrycode", RadioSearchKind.COUNTRY_CODE.optionName)
        assertEquals(ComponentId.RADIO_SEARCH_COUNTRY_CODE_PREVIOUS, RadioSearchKind.COUNTRY_CODE.previousButton)
        assertEquals(ComponentId.RADIO_SEARCH_COUNTRY_CODE_NEXT, RadioSearchKind.COUNTRY_CODE.nextButton)
    }
}
