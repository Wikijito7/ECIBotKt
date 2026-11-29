package es.wokis.localization

/**
 * Message keys used by the gateway-neutral command router itself.
 *
 * They cover failures raised before a handler can answer: an uncaught handler error and a slash
 * command the runtime has no handler for. They use the shared `lang.yml` catalog in `:core`, the
 * source of truth the root Kord `LocalizationKeys` is generated from, so both adapters render the
 * same text.
 */
object CommandMessageKeys {
    const val COMMAND_FAILED_GENERIC = "command_failed_generic"
    const val COMMAND_UNSUPPORTED = "command_unsupported"
}
