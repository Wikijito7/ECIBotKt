package es.wokis.localization

/**
 * Message keys used by the gateway-neutral command router itself.
 *
 * They cover failures raised before a handler can answer: an uncaught handler error and a slash
 * command the runtime has no handler for. Keys are resolved against the shared `lang.yml` catalog
 * in `:core`, the single source of truth for both locales.
 */
object CommandMessageKeys {
    const val COMMAND_FAILED_GENERIC = "command_failed_generic"
    const val COMMAND_UNSUPPORTED = "command_unsupported"
}
