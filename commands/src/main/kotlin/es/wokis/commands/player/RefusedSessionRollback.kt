package es.wokis.commands.player

import es.wokis.player.engine.PlayerEngine
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Rollback of a player session the voice adapter refused to open.
 *
 * Kept out of [PlayerMessageCoordinator] so the coordinator stays a message/event owner only; the rule
 * is unchanged: a refused session never installed a pipeline, so an already started track would stay
 * silent with a ghost current entry.
 */
internal object RefusedSessionRollback {

    private val LOG = LoggerFactory.getLogger(RefusedSessionRollback::class.java)

    /** Clears the live player state left behind by a refused connection; an idle engine is left alone. */
    suspend fun rollback(engine: PlayerEngine) {
        val snapshot = engine.snapshot()
        if (!snapshot.hasActiveTrack && snapshot.queue.isEmpty()) return
        try {
            engine.stop()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            LOG.warn("Could not roll back the refused player session", error)
        }
    }
}
