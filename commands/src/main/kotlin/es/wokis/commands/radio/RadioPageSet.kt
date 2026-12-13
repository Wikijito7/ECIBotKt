package es.wokis.commands.radio

import es.wokis.message.ComponentId

/**
 * Single source of truth for the paginated radio surfaces.
 *
 * Each entry owns the previous/next pair of its navigation controls and the first/last/go-to ids of
 * its jump controls. Every surface — list, both searches and country codes — renders them in one
 * shared action row, so no other place re-declares these id groups.
 */
enum class RadioPageSet(
    val previous: ComponentId,
    val next: ComponentId,
    val first: ComponentId,
    val last: ComponentId,
    val goto: ComponentId,
) {
    LIST(
        previous = ComponentId.RADIO_LIST_PREVIOUS,
        next = ComponentId.RADIO_LIST_NEXT,
        first = ComponentId.RADIO_LIST_FIRST,
        last = ComponentId.RADIO_LIST_LAST,
        goto = ComponentId.RADIO_LIST_GOTO,
    ),
    SEARCH_NAME(
        previous = ComponentId.RADIO_SEARCH_NAME_PREVIOUS,
        next = ComponentId.RADIO_SEARCH_NAME_NEXT,
        first = ComponentId.RADIO_SEARCH_NAME_FIRST,
        last = ComponentId.RADIO_SEARCH_NAME_LAST,
        goto = ComponentId.RADIO_SEARCH_NAME_GOTO,
    ),
    SEARCH_COUNTRY_CODE(
        previous = ComponentId.RADIO_SEARCH_COUNTRY_CODE_PREVIOUS,
        next = ComponentId.RADIO_SEARCH_COUNTRY_CODE_NEXT,
        first = ComponentId.RADIO_SEARCH_COUNTRY_CODE_FIRST,
        last = ComponentId.RADIO_SEARCH_COUNTRY_CODE_LAST,
        goto = ComponentId.RADIO_SEARCH_COUNTRY_CODE_GOTO,
    ),
    COUNTRY_CODES(
        previous = ComponentId.RADIO_COUNTRYCODES_PREVIOUS,
        next = ComponentId.RADIO_COUNTRYCODES_NEXT,
        first = ComponentId.RADIO_COUNTRYCODES_FIRST,
        last = ComponentId.RADIO_COUNTRYCODES_LAST,
        goto = ComponentId.RADIO_COUNTRYCODES_GOTO,
    ),
    ;

    /** Previous/next ids of the shared action row. */
    val paginationIds: List<ComponentId> get() = listOf(previous, next)

    /** First/last/go-to ids emitted by the shared action row. */
    val jumpIds: List<ComponentId> get() = listOf(first, last, goto)

    /** First/last ids, i.e. the jump ids without the go-to modal trigger. */
    val boundaryIds: List<ComponentId> get() = listOf(first, last)

    companion object {

        /** Page set whose previous arrow is [id], or null when [id] is not a previous arrow. */
        fun forPrevious(id: ComponentId): RadioPageSet? = entries.firstOrNull { it.previous == id }

        /** Page set whose next arrow is [id], or null when [id] is not a next arrow. */
        fun forNext(id: ComponentId): RadioPageSet? = entries.firstOrNull { it.next == id }

        /** Page set whose first button is [id], or null when [id] is not a first button. */
        fun forFirst(id: ComponentId): RadioPageSet? = entries.firstOrNull { it.first == id }

        /** Page set whose last button is [id], or null when [id] is not a last button. */
        fun forLast(id: ComponentId): RadioPageSet? = entries.firstOrNull { it.last == id }

        /** Page set whose go-to button is [id], or null when [id] is not a go-to button. */
        fun forGoto(id: ComponentId): RadioPageSet? = entries.firstOrNull { it.goto == id }
    }
}
