package es.wokis.jda.command

import es.wokis.commands.neutral.CommandResponder
import es.wokis.commands.neutral.CommandResponse
import es.wokis.commands.neutral.ViewCommandResponder
import es.wokis.message.MessageView
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent

/**
 * JDA implementation of the neutral responder contracts.
 *
 * A mutex serializes REST actions through an explicit state machine: a successful call commits the
 * new state and a failed response restores the previous one. A failed defer is different: JDA flips
 * its acknowledgement flag before the REST call finishes, so the interaction is already consumed
 * locally and a retry or fallback reply can only fail with a double-ack error. That state is
 * therefore terminal and [canRespond] turns false. After a successful defer the response edits the
 * original message, and its ephemeral flag is ignored because the defer fixed visibility. Text and
 * composed views share the same one-response budget per interaction.
 */
class JdaCommandResponder internal constructor(
    private val delegate: InteractionResponseDelegate,
) : CommandResponder, ViewCommandResponder {

    constructor(event: SlashCommandInteractionEvent) : this(JdaInteractionResponseDelegate(event))

    private val mutex = Mutex()

    @Volatile
    private var state = ResponseState.IDLE

    override val canRespond: Boolean
        get() = state == ResponseState.IDLE || state == ResponseState.DEFERRED

    override suspend fun defer(ephemeral: Boolean) {
        mutex.withLock {
            when (state) {
                ResponseState.IDLE -> Unit

                ResponseState.DEFERRING, ResponseState.DEFERRED ->
                    error("The interaction has already been deferred")

                ResponseState.ACK_FAILED ->
                    error("The interaction acknowledgement failed and cannot be retried")

                ResponseState.RESPONDING, ResponseState.RESPONDED ->
                    error("The interaction has already been answered")
            }

            state = ResponseState.DEFERRING
            try {
                delegate.defer(ephemeral)
            } catch (error: Throwable) {
                // 10062/Unknown interaction is only the visible case: JDA marks the interaction
                // acknowledged before the REST call, so every failed ack is terminal here.
                state = ResponseState.ACK_FAILED
                throw error
            }
            state = ResponseState.DEFERRED
        }
    }

    override suspend fun respond(response: CommandResponse) {
        answer { previous ->
            if (previous == ResponseState.DEFERRED) {
                delegate.editOriginal(response.content)
            } else {
                delegate.reply(response.content, response.ephemeral)
            }
        }
    }

    override suspend fun respond(view: MessageView) {
        answer { previous ->
            if (previous == ResponseState.DEFERRED) {
                delegate.editOriginal(view)
            } else {
                delegate.reply(view, ephemeral = false)
            }
        }
    }

    private suspend fun answer(send: suspend (ResponseState) -> Unit) {
        mutex.withLock {
            val previous = state
            when (previous) {
                ResponseState.IDLE, ResponseState.DEFERRED -> Unit

                ResponseState.DEFERRING ->
                    error("The interaction is being deferred and cannot be answered yet")

                ResponseState.ACK_FAILED ->
                    error("The interaction acknowledgement failed and cannot be answered")

                ResponseState.RESPONDING, ResponseState.RESPONDED ->
                    error("The interaction has already been answered")
            }

            state = ResponseState.RESPONDING
            try {
                send(previous)
            } catch (error: Throwable) {
                state = previous
                throw error
            }
            state = ResponseState.RESPONDED
        }
    }

    private enum class ResponseState {
        IDLE,
        DEFERRING,
        DEFERRED,
        ACK_FAILED,
        RESPONDING,
        RESPONDED,
    }
}
