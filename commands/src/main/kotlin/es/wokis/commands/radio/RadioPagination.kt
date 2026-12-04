package es.wokis.commands.radio

import es.wokis.message.ComponentId

/** Inline name columns per radio page; two columns leave room for the longer station names. */
internal const val RADIO_LIST_COLUMNS = 2

/** Station names longer than this are truncated and ellipsized before rendering. */
internal const val RADIO_NAME_MAX_LENGTH = 40

/** Country codes per `/radio countrycodes` page; the list is grouped into fields per page. */
internal const val RADIO_COUNTRY_CODES_PER_PAGE = 100

internal const val FIRST_RADIO_PAGE = 1

/** Shared guard message for every radio embed reply. */
internal const val RADIO_VIEW_RESPONDER_REQUIRED =
    "The radio reply is an embed, so the adapter must provide a view-capable responder"

private const val ELLIPSIS = "…"
private const val ESCAPE_PREFIX = "\\"
private const val COLUMN_SEPARATOR = "\u2800\u2800\n"
private const val PAYLOAD_SEPARATOR = "::"

/** Gateway limit for one embed field value; a column never grows past it. */
private const val COLUMN_LENGTH_LIMIT = 1024

private val LEADING_MARKER = Regex("^[#*-]")

/**
 * Pagination state one rendered radio page carries on its single action row.
 *
 * The previous/next pair also identifies the surface: [RadioPageSet] derives the matching
 * first/last/go-to ids from it, so the row always carries ids of one page set. [query] is the
 * search term for `/radio search` pages and null for `/radio list`, so each page recomputes the
 * same lookup Kord's `RadioSearchNameCommand`/`RadioSearchCountryCodeCommand` use.
 */
data class RadioPageRequest(
    val currentPage: Int,
    val pageCount: Int,
    val previous: ComponentId,
    val next: ComponentId,
    val query: String? = null,
)

/**
 * Display columns: escaped, truncated names split into at most [RADIO_LIST_COLUMNS] balanced
 * blocks. When a balanced block would pass the gateway field limit, the names that do not fit move
 * to the next column, queue-style, so every rendered embed field stays valid.
 */
internal fun radioColumns(stations: List<RadioStation>): List<String> {
    val names = stations.map { station -> displayName(station.name) }
    val columns = mutableListOf<String>()
    var index = 0
    while (index < names.size && columns.size < RADIO_LIST_COLUMNS) {
        val remainingColumns = RADIO_LIST_COLUMNS - columns.size
        val targetSize = (names.size - index + remainingColumns - 1) / remainingColumns
        val (column, nextIndex) = buildRadioColumn(names, index, targetSize)
        columns += column
        index = nextIndex
    }
    return columns
}

/**
 * One column holding up to [targetSize] names from [startIndex]. It stops early when appending the
 * next name would pass [COLUMN_LENGTH_LIMIT], leaving that name for the following column.
 */
private fun buildRadioColumn(names: List<String>, startIndex: Int, targetSize: Int): Pair<String, Int> {
    val column = StringBuilder()
    var index = startIndex
    while (index < names.size && index < startIndex + targetSize) {
        val name = names[index]
        val separatorLength = if (column.isEmpty()) 0 else COLUMN_SEPARATOR.length
        if (column.isNotEmpty() && column.length + separatorLength + name.length > COLUMN_LENGTH_LIMIT) break
        if (column.isNotEmpty()) column.append(COLUMN_SEPARATOR)
        column.append(name)
        index++
    }
    return column.toString() to index
}

/**
 * Wire payload for a radio page button: `page` for the plain list, `page::query` for a search.
 *
 * The neutral component context only receives the payload, so the page travels with it. Splitting
 * on the `::` separator recovers the page and keeps the query intact, including a query containing
 * the separator itself.
 *
 * Navigation arrows carry the page they were rendered on. Jump controls (first, go-to and last)
 * carry their absolute target page, so a stale click is clamped against the freshly reported page
 * count instead of reading the rendered message.
 */
internal fun radioPagePayload(page: Int, query: String?): String =
    if (query.isNullOrEmpty()) page.toString() else "$page$PAYLOAD_SEPARATOR$query"

/** 1-based page encoded in a radio payload; the first page when absent or malformed. */
internal fun radioPageFromPayload(payload: String?): Int =
    radioPageOrNullFromPayload(payload) ?: FIRST_RADIO_PAGE

/** 1-based page encoded in a radio payload, or null when the payload is absent or malformed. */
internal fun radioPageOrNullFromPayload(payload: String?): Int? =
    payload?.substringBefore(PAYLOAD_SEPARATOR)?.toIntOrNull()?.takeIf { it >= FIRST_RADIO_PAGE }

/** Search term encoded in a radio payload, or null when the payload carries none. */
internal fun radioQueryFromPayload(payload: String?): String? =
    payload?.substringAfter(PAYLOAD_SEPARATOR, "")?.takeIf(String::isNotEmpty)

/** Clamps [page] into `1..pageCount`, tolerating a malformed page count below the first page. */
internal fun coerceRadioPage(page: Int, pageCount: Int): Int =
    page.coerceIn(FIRST_RADIO_PAGE, pageCount.coerceAtLeast(FIRST_RADIO_PAGE))

/**
 * Target page of a first/last click: the absolute page the button carried, clamped into the
 * freshly reported page count. A missing or malformed payload falls back to the clicked boundary
 * instead of teleporting a crafted last click to the first page.
 */
internal fun radioBoundaryTarget(first: Boolean, payload: String?, pageCount: Int): Int {
    if (first) return FIRST_RADIO_PAGE

    val requested = radioPageOrNullFromPayload(payload) ?: pageCount
    return coerceRadioPage(requested, pageCount)
}

/** Country-code pages: Kord's field grouping is applied per page, so each page stays inside limits. */
internal fun radioCountryCodePages(countryCodes: List<String>): List<List<String>> =
    countryCodes.chunked(RADIO_COUNTRY_CODES_PER_PAGE)

/** Page reached by one step in [forward]'s direction, never below the first page. */
internal fun adjacentRadioPage(currentPage: Int, forward: Boolean): Int =
    (currentPage + if (forward) 1 else -1).coerceAtLeast(FIRST_RADIO_PAGE)

private fun displayName(name: String): String =
    (if (LEADING_MARKER.containsMatchIn(name)) ESCAPE_PREFIX else "") + name.takeAtMost(RADIO_NAME_MAX_LENGTH)

/**
 * Kord's `takeAtMost`, shared by the rendered names and the autocomplete choices: values at or
 * above [maxLength] are trimmed and ellipsized.
 */
internal fun String.takeAtMost(maxLength: Int): String =
    if (length < maxLength) this else take(maxLength - 2).trim() + ELLIPSIS
