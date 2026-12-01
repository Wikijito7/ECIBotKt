package es.wokis.jda.player

import es.wokis.player.engine.model.PlayerSnapshot

/**
 * Session guards for [JdaGuildPlayerVoiceAdapter].
 *
 * They live outside the adapter so its class keeps one voice-session lifecycle, not every predicate;
 * the rules themselves are unchanged: ownership decides foreign sessions, the engine snapshot decides
 * idleness, and the session generation decides which `Stopped` event may close a connection.
 */
internal object VoiceSessionGuards {

    /** A session is foreign only when this adapter holds no ownership of the current connection. */
    fun isForeignSession(ownsSession: Boolean, connectedOrConnecting: Boolean): Boolean =
        !ownsSession && connectedOrConnecting

    /** Idle means the engine kept neither an active track nor queued work. */
    fun stayedIdle(snapshot: PlayerSnapshot): Boolean =
        !snapshot.hasActiveTrack && snapshot.queue.isEmpty()

    /**
     * A `Stopped` disconnect applies only to the session it belongs to: no newer pipeline was installed
     * since [requestedGeneration], the adapter is not closing, and the engine is idle again.
     */
    fun stoppedDisconnectApplies(
        requestedGeneration: Long,
        currentGeneration: Long,
        closing: Boolean,
        presentation: JdaPlayerPresentation,
    ): Boolean = !closing &&
        currentGeneration == requestedGeneration &&
        !presentation.activeTrack &&
        presentation.queueSize == 0
}
