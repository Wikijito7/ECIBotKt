package es.wokis.commands.neutral

/**
 * Gateway-neutral description of one modal submission: the interaction it belongs to plus the value
 * typed into its single text input.
 */
data class ModalContext(
    val interaction: ComponentContext,
    val value: String,
)
