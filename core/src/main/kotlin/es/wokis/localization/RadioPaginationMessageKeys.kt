package es.wokis.localization

/**
 * Message keys for the radio go-to-page modal errors.
 *
 * The buttons and modal labels reuse the shared paginated-embed keys; only the two public error
 * messages live here so the established radio key set stays untouched.
 */
object RadioPaginationMessageKeys {
    const val RADIO_GOTO_OUT_OF_RANGE = "radio_pagination_goto_out_of_range"
    const val RADIO_GOTO_LOOKUP_ERROR = "radio_pagination_goto_lookup_error"
}
