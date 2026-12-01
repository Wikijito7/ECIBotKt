package es.wokis.commands.radio

import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.PlayerMessageKeys
import es.wokis.localization.RadioMessageKeys
import es.wokis.localization.RadioPaginationMessageKeys
import es.wokis.message.ActionRowView
import es.wokis.message.ButtonStyle
import es.wokis.message.ButtonView
import es.wokis.message.ComponentId
import es.wokis.message.EmbedFieldView
import es.wokis.message.EmbedView
import es.wokis.message.MessageView
import es.wokis.message.ModalView
import es.wokis.player.message.PLAYER_BRAND_COLOR

private const val PREVIOUS_EMOJI = "⬅"
private const val NEXT_EMOJI = "➡"
private const val FIRST_EMOJI = "⏮"
private const val LAST_EMOJI = "⏭"
private const val GOTO_EMOJI = "🔢"
private const val BLANK_FIELD_VALUE = "\u2800"
private const val MAX_FIELD_LENGTH = 1000
private const val MAX_FIELDS = 25
private const val ITEMS_PER_LINE = 8
private const val REGIONAL_INDICATOR_A_CODE_POINT = 0x1F1E6
private const val UNKNOWN_COUNTRY_CODE = "UNK"
private const val UNKNOWN_COUNTRY_FLAG = "❓"

/**
 * Builds the neutral radio views.
 *
 * `/radio list` and both searches share one layout (two inline name columns, each one block of
 * names, page footer and a single action row with first/previous/go-to/next/last).
 * `/radio countrycodes` keeps Kord's flag fields and renders the same single action row. The ids of
 * every surface come from [RadioPageSet], and the current page is shown by the embed footer only:
 * no disabled counter button occupies a row slot.
 */
class RadioMessageViewFactory(
    private val localizationService: GuildLocalizationService,
) {

    suspend fun createListPage(
        stations: List<RadioStation>,
        request: RadioPageRequest,
        guildId: GuildId? = null,
        guildDefaultLocale: LocaleCode? = null,
    ): MessageView {
        val columns = radioColumns(stations)
        return MessageView(
            embed = EmbedView(
                title = getString(RadioMessageKeys.RADIO_LIST_EMBED_TITLE, guildId, guildDefaultLocale),
                description = getString(RadioMessageKeys.RADIO_LIST_EMBED_DESCRIPTION, guildId, guildDefaultLocale),
                color = PLAYER_BRAND_COLOR,
                fields = if (columns.isEmpty()) {
                    emptyList()
                } else {
                    List(RADIO_LIST_COLUMNS) { index ->
                        EmbedFieldView(
                            name = BLANK_FIELD_VALUE,
                            value = columns.getOrNull(index).orEmpty().ifEmpty { BLANK_FIELD_VALUE },
                            inline = true,
                        )
                    }
                },
                footer = pageFooter(request.currentPage, request.pageCount, guildId, guildDefaultLocale),
            ),
            rows = if (request.pageCount > 1) {
                listOfNotNull(
                    paginationRow(
                        pageSet = request.pageSet(),
                        currentPage = request.currentPage,
                        pageCount = request.pageCount,
                        query = request.query,
                        guildId = guildId,
                        guildDefaultLocale = guildDefaultLocale,
                    ),
                )
            } else {
                emptyList()
            },
        )
    }

    suspend fun createCountryCodesPage(
        countryCodes: List<String>,
        currentPage: Int,
        pageCount: Int,
        guildId: GuildId? = null,
        guildDefaultLocale: LocaleCode? = null,
    ): MessageView = MessageView(
        embed = EmbedView(
            title = getString(RadioMessageKeys.RADIO_COUNTRYCODES_EMBED_TITLE, guildId, guildDefaultLocale),
            color = PLAYER_BRAND_COLOR,
            fields = groupCountryCodesToFields(countryCodes).map { field ->
                EmbedFieldView(name = BLANK_FIELD_VALUE, value = field, inline = false)
            },
            footer = if (pageCount > 1) {
                pageFooter(currentPage, pageCount, guildId, guildDefaultLocale)
            } else {
                null
            },
        ),
        rows = if (pageCount > 1) {
            listOfNotNull(
                paginationRow(
                    pageSet = RadioPageSet.COUNTRY_CODES,
                    currentPage = currentPage,
                    pageCount = pageCount,
                    query = null,
                    guildId = guildId,
                    guildDefaultLocale = guildDefaultLocale,
                ),
            )
        } else {
            emptyList()
        },
    )

    /** The GoTo modal: the typed page number is validated by the submission handler. */
    suspend fun createGotoModal(
        goto: ComponentId,
        pageCount: Int,
        query: String?,
        guildId: GuildId? = null,
        guildDefaultLocale: LocaleCode? = null,
    ): ModalView = ModalView(
        componentId = goto,
        title = getString(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_TITLE, guildId, guildDefaultLocale),
        label = getString(PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_LABEL, guildId, guildDefaultLocale),
        placeholder = localizationService.getStringFormat(
            key = PlayerMessageKeys.PAGINATED_EMBED_GOTO_MODAL_PLACEHOLDER,
            guildId = guildId,
            guildDefaultLocale = guildDefaultLocale,
            arguments = arrayOf<Any>(pageCount),
        ),
        maxLength = pageCount.toString().length.coerceAtLeast(FIRST_RADIO_PAGE),
        payload = radioPagePayload(pageCount, query),
    )

    /** Out-of-range go-to page: a dedicated reply instead of a silently clamped first page. */
    suspend fun createGotoOutOfRange(
        pageCount: Int,
        guildId: GuildId? = null,
        guildDefaultLocale: LocaleCode? = null,
    ): MessageView = MessageView(
        content = localizationService.getStringFormat(
            key = RadioPaginationMessageKeys.RADIO_GOTO_OUT_OF_RANGE,
            guildId = guildId,
            guildDefaultLocale = guildDefaultLocale,
            arguments = arrayOf<Any>(pageCount),
        ),
    )

    /** A go-to lookup that failed or has no pages at all. */
    suspend fun createGotoLookupError(
        guildId: GuildId? = null,
        guildDefaultLocale: LocaleCode? = null,
    ): MessageView = MessageView(
        content = getString(RadioPaginationMessageKeys.RADIO_GOTO_LOOKUP_ERROR, guildId, guildDefaultLocale),
    )

    /**
     * The single pagination row of a page: first, previous, go-to, next and last, in that order.
     *
     * Every surface renders this row; [RadioPageSet] supplies the ids, so no control re-declares an
     * id and the go-to id is never reused as a disabled counter. Null when the page cannot be
     * resolved to a page set, and the page then renders no controls.
     */
    private suspend fun paginationRow(
        pageSet: RadioPageSet?,
        currentPage: Int,
        pageCount: Int,
        query: String?,
        guildId: GuildId?,
        guildDefaultLocale: LocaleCode?,
    ): ActionRowView? = pageSet?.let { set ->
        ActionRowView(
            buttons = paginationButtons(set, currentPage, pageCount, query, guildId, guildDefaultLocale),
        )
    }

    /**
     * Five buttons: first/last carry the absolute boundary page and the go-to button carries the
     * page count, so a stale click is clamped against the freshly reported range instead of the
     * rendered message.
     */
    private suspend fun paginationButtons(
        pageSet: RadioPageSet,
        currentPage: Int,
        pageCount: Int,
        query: String?,
        guildId: GuildId?,
        guildDefaultLocale: LocaleCode?,
    ): List<ButtonView> {
        val context = PaginationContext(query, guildId, guildDefaultLocale)
        return listOf(
            navButton(
                componentId = pageSet.first,
                labelKey = PlayerMessageKeys.PAGINATED_EMBED_FIRST_BUTTON_LABEL,
                emoji = FIRST_EMOJI,
                payloadPage = FIRST_RADIO_PAGE,
                context = context,
                disabled = currentPage <= FIRST_RADIO_PAGE,
            ),
            navButton(
                componentId = pageSet.previous,
                labelKey = PlayerMessageKeys.PAGINATED_EMBED_PREVIOUS_BUTTON_LABEL,
                emoji = PREVIOUS_EMOJI,
                payloadPage = currentPage,
                context = context,
                disabled = currentPage <= FIRST_RADIO_PAGE,
            ),
            navButton(
                componentId = pageSet.goto,
                labelKey = PlayerMessageKeys.PAGINATED_EMBED_GOTO_BUTTON_LABEL,
                emoji = GOTO_EMOJI,
                payloadPage = pageCount,
                context = context,
                style = ButtonStyle.PRIMARY,
            ),
            navButton(
                componentId = pageSet.next,
                labelKey = PlayerMessageKeys.PAGINATED_EMBED_NEXT_BUTTON_LABEL,
                emoji = NEXT_EMOJI,
                payloadPage = currentPage,
                context = context,
                disabled = currentPage >= pageCount,
            ),
            navButton(
                componentId = pageSet.last,
                labelKey = PlayerMessageKeys.PAGINATED_EMBED_LAST_BUTTON_LABEL,
                emoji = LAST_EMOJI,
                payloadPage = pageCount,
                context = context,
                disabled = currentPage >= pageCount,
            ),
        )
    }

    /** Localized state shared by every button of one pagination row. */
    private data class PaginationContext(
        val query: String?,
        val guildId: GuildId?,
        val guildDefaultLocale: LocaleCode?,
    )

    /** One navigation button; [payloadPage] is the page the payload reports for the click. */
    private suspend fun navButton(
        componentId: ComponentId,
        labelKey: String,
        emoji: String,
        payloadPage: Int,
        context: PaginationContext,
        style: ButtonStyle = ButtonStyle.SECONDARY,
        disabled: Boolean = false,
    ): ButtonView = ButtonView(
        componentId = componentId,
        label = getString(labelKey, context.guildId, context.guildDefaultLocale),
        emoji = emoji,
        style = style,
        disabled = disabled,
        payload = radioPagePayload(payloadPage, context.query),
    )

    private suspend fun pageFooter(
        currentPage: Int,
        pageCount: Int,
        guildId: GuildId?,
        guildDefaultLocale: LocaleCode?,
    ): String = localizationService.getStringFormat(
        key = PlayerMessageKeys.PAGINATED_EMBED_FOOTER,
        guildId = guildId,
        guildDefaultLocale = guildDefaultLocale,
        arguments = arrayOf<Any>(currentPage, pageCount),
    )

    private suspend fun getString(key: String, guildId: GuildId?, guildDefaultLocale: LocaleCode?): String =
        localizationService.getString(key = key, guildId = guildId, guildDefaultLocale = guildDefaultLocale)
}

/**
 * Renders one catalog page with the control set of [kind] (null = plain list). A failed or missing
 * lookup renders the empty first page Kord renders when the remote data is null.
 */
internal suspend fun RadioMessageViewFactory.radioPageView(
    page: RadioPage?,
    kind: RadioSearchKind?,
    query: String?,
    guildId: GuildId?,
    guildDefaultLocale: LocaleCode?,
): MessageView {
    val pageSet = kind.toRadioPageSet()
    return createListPage(
        stations = page?.stations.orEmpty(),
        request = RadioPageRequest(
            currentPage = page?.currentPage ?: FIRST_RADIO_PAGE,
            pageCount = page?.maxPage ?: FIRST_RADIO_PAGE,
            previous = pageSet.previous,
            next = pageSet.next,
            query = query,
        ),
        guildId = guildId,
        guildDefaultLocale = guildDefaultLocale,
    )
}

/**
 * Page set of a rendered list page: the previous/next pair the request carries is enough to locate
 * it, since [RadioPageSet] owns every id of a surface. Null when neither id belongs to a page set.
 */
private fun RadioPageRequest.pageSet(): RadioPageSet? =
    RadioPageSet.forPrevious(previous) ?: RadioPageSet.forNext(next)

/** Kord's country-code field layout: one flag per code, eight per line, inside embed limits. */
private fun groupCountryCodesToFields(countryCodes: List<String>): List<String> {
    if (countryCodes.isEmpty()) return emptyList()

    val formattedCodes = countryCodes.map { code -> "${flagEmoji(code)} $code" }
    val fields = mutableListOf<String>()
    var currentField = StringBuilder()

    formattedCodes.forEachIndexed { index, code ->
        val isLastItem = index == formattedCodes.lastIndex
        val fitsLine = (index + 1) % ITEMS_PER_LINE == 0 || isLastItem
        val separator = if (fitsLine) "" else BLANK_FIELD_VALUE
        val nextLength = currentField.length + code.length + separator.length +
            if ((index + 1) % ITEMS_PER_LINE == 0) 1 else 0

        if (nextLength > MAX_FIELD_LENGTH && currentField.isNotEmpty()) {
            fields.add(currentField.toString())
            currentField = StringBuilder()
            if (fields.size >= MAX_FIELDS) {
                return fields
            }
        }

        currentField.append(code)
        if (!isLastItem) {
            currentField.append(if ((index + 1) % ITEMS_PER_LINE == 0) "\n" else separator)
        }
    }

    if (currentField.isNotEmpty() && fields.size < MAX_FIELDS) {
        fields.add(currentField.toString())
    }
    return fields
}

/** Kord's regional-indicator flag for a two-letter code, or a question mark for `UNK`. */
private fun flagEmoji(countryCode: String): String = if (countryCode == UNKNOWN_COUNTRY_CODE) {
    UNKNOWN_COUNTRY_FLAG
} else {
    countryCode.uppercase().map { character ->
        Character.toChars(REGIONAL_INDICATOR_A_CODE_POINT + (character - 'A')).joinToString("")
    }.joinToString("")
}
