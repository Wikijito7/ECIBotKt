package es.wokis.commands.neutral

/**
 * Neutral responder for a single command invocation.
 *
 * Contract:
 * - At most one successful [defer] call and at most one successful [respond] call are allowed
 *   per invocation.
 * - A [respond] before [defer] is an immediate response and uses [CommandResponse.ephemeral].
 * - After a successful [defer] the response edits the original (deferred) message. Visibility
 *   is fixed by the [defer] call and [CommandResponse.ephemeral] must not change it.
 * - A second [defer] after a successful [defer] is rejected, as are [defer] after a successful
 *   [respond] and a second [respond] after a successful [respond]. Rejections are programming
 *   errors and must not issue another gateway call.
 * - A failed [defer] is terminal: the gateway may already have consumed the acknowledgement, so
 *   the responder rejects further calls and [canRespond] becomes false. A failed [respond] keeps
 *   its previous state and may be retried.
 */
interface CommandResponder {

    /**
     * Whether this invocation can still accept a [defer] or [respond] call. Implementations return
     * false once the interaction is acknowledged terminally, including after a failed [defer].
     */
    val canRespond: Boolean get() = true

    /**
     * Acknowledges the invocation without content.
     *
     * @param ephemeral whether the eventual deferred response is ephemeral; this cannot be
     * changed by the later [respond] call.
     */
    suspend fun defer(ephemeral: Boolean = false)

    /**
     * Sends the text response or edits the deferred original when [defer] was called first.
     */
    suspend fun respond(response: CommandResponse)
}
