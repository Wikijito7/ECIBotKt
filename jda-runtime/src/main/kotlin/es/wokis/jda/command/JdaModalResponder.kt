package es.wokis.jda.command

/**
 * A modal submission is handled by the same JDA responder state machine as a button click; the
 * only difference is the event-backed delegate, which rejects [es.wokis.message.ModalView] replies.
 */
typealias JdaModalResponder = JdaComponentResponder

/** A modal submission delegate is the shared [ComponentResponseDelegate] without modal replies. */
internal typealias ModalResponseDelegate = ComponentResponseDelegate
