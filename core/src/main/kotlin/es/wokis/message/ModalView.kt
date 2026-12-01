package es.wokis.message

/**
 * Gateway-neutral single-input modal: the component id the submit event resolves to, a title and
 * the one labelled text input the user fills in.
 *
 * [payload] is appended to [componentId] as `::<payload>` so the submission can recover the state
 * the clicked button carried (the page count and, for a search, the query).
 */
data class ModalView(
    val componentId: ComponentId,
    val title: String,
    val label: String,
    val placeholder: String,
    val maxLength: Int,
    val payload: String? = null,
) {

    companion object {

        /** Custom id of the single text input carried by every modal. */
        const val INPUT_ID = "value"
    }
}
