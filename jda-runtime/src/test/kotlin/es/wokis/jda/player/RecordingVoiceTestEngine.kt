package es.wokis.jda.player

import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.audio.ContinuousPlayerAudioStream
import es.wokis.player.engine.audio.PlayerAudioState
import es.wokis.player.engine.event.PlayerEvent
import es.wokis.player.engine.model.PlayerSnapshot
import es.wokis.player.engine.model.PlayerTrack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * Stateful [PlayerEngine] fake for reconnect regressions: the snapshot queue is real mutable state,
 * so "queue preserved" and "engine stopped" are observable instead of stubbed.
 */
internal class RecordingVoiceTestEngine : PlayerEngine {

    private val eventFlow = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 32)

    override val events: Flow<PlayerEvent> = eventFlow

    var state = PlayerSnapshot()
        private set

    var stopCalls = 0
        private set

    val playedRadios = mutableListOf<String>()

    fun setState(snapshot: PlayerSnapshot) {
        state = snapshot
    }

    suspend fun emit(event: PlayerEvent) {
        eventFlow.emit(event)
    }

    suspend fun finishRadio(queueAfter: List<PlayerTrack> = emptyList()) {
        state = PlayerSnapshot(queue = queueAfter)
        eventFlow.emit(PlayerEvent.TrackEnded(queueEmpty = queueAfter.isEmpty()))
    }

    override suspend fun stop(): Boolean {
        stopCalls += 1
        state = PlayerSnapshot()
        eventFlow.emit(PlayerEvent.Stopped)
        return true
    }

    override suspend fun playRadio(radioName: String, radioUrl: String, customFavicon: String) {
        playedRadios += radioName
        val track = PlayerTrack(
            identifier = radioUrl,
            title = radioName,
            author = "Radio",
            uri = radioUrl,
            isStream = true,
            customName = radioName,
            customFavicon = customFavicon,
        )
        state = state.copy(current = track, hasActiveTrack = true)
        eventFlow.emit(PlayerEvent.TrackStarted(track))
        eventFlow.emit(PlayerEvent.QueueChanged(snapshot()))
    }

    override fun snapshot(): PlayerSnapshot = state

    override fun isPaused(): Boolean = state.paused

    override fun isQueueEmpty(): Boolean = state.queue.isEmpty()

    override fun audioStream(): ContinuousPlayerAudioStream = RecordingVoiceTestStream()

    override fun close() = Unit

    override suspend fun loadAndPlay(url: String, addToFront: Boolean): Nothing = unsupported()

    override suspend fun loadAndPlayMultiple(tracks: List<String>): Nothing = unsupported()

    override suspend fun loadAndPlayMultipleWithCustomName(tracks: List<String>, customName: String): Nothing =
        unsupported()

    override suspend fun loadAndPlayTts(message: String, customName: String?): Nothing = unsupported()

    override suspend fun pause(): Nothing = unsupported()

    override suspend fun resume(): Nothing = unsupported()

    override suspend fun skip(): Nothing = unsupported()

    override suspend fun shuffle(): Nothing = unsupported()

    override suspend fun moveTrackToNext(searchTerm: String): Nothing = unsupported()

    private fun unsupported(): Nothing = error("not used by the reconnect regression")
}

internal class RecordingVoiceTestStream : ContinuousPlayerAudioStream {

    override fun next(): PlayerAudioState = PlayerAudioState.PausedSilence

    override fun close() = Unit
}
