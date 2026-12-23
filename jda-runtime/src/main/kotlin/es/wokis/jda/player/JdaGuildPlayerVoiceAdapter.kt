package es.wokis.jda.player

import es.wokis.jda.voice.JdaAudioSendHandler
import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.audio.ContinuousPlayerAudioStream
import es.wokis.player.engine.event.PlayerEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import net.dv8tion.jda.api.managers.AudioManager
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

private const val CLOSE_TIMEOUT_MILLIS = 5_000L
private const val DISCONNECT_POLL_MILLIS = 50L

/**
 * Upper bound for the background reap that keeps a reconnect token alive after its reopen, waiting
 * for the gateway to report the close as our own self leave. The event normally arrives during the
 * disconnect confirmation; this only covers a JDA audio close that lands before its gateway voice
 * state update. On expiry the token and the self-leave expectation are both released.
 */
private const val SELF_LEAVE_GRACE_MILLIS = 2_000L

/** Result of one connect request, distinguishing our own reconnect from a foreign session. */
internal enum class JdaVoiceConnectResult {
    CONNECTED,
    RECONNECTING,
    FOREIGN_SESSION,
    CLOSING,
}

/**
 * Well above any realistic per-guild burst, so emitting a rapid TrackQueued/QueueChanged run never
 * suspends the engine's serial event loop; overflow suspends instead of dropping.
 */
private const val EVENT_FAN_OUT_CAPACITY = 256

private fun AudioManager.isConnectedOrConnecting(): Boolean =
    isConnected || connectionStatus != ConnectionStatus.NOT_CONNECTED

/**
 * JDA's `closeAudioConnection()` is queued on its audio pool, so a fixed delay may reopen while the
 * old `AudioConnection` still exists and `openAudioConnection()` silently no-ops. Poll until JDA
 * reports no connection at all, matching the predicate every adapter guard uses; the caller bounds
 * this wait with a timeout.
 */
private suspend fun awaitAudioDisconnect(guild: Guild) {
    while (guild.audioManager.isConnectedOrConnecting()) {
        delay(DISCONNECT_POLL_MILLIS)
    }
}

/**
 * Clears JDA's sending-handler slot only when this close detached a pipeline; a close for a session
 * that never installed one must not clear the slot of another voice path.
 *
 * The receiver is the [Guild] so `audioManager` is resolved lazily, only when a pipeline was
 * actually detached: a close for a session that never installed one must not touch the guild's
 * audio manager at all (a guild JDA never hydrated has none).
 *
 * @return the failure from clearing the slot, if any.
 */
private fun Guild.clearSendingHandlerSlot(hasInstalledPipeline: Boolean): Throwable? =
    if (hasInstalledPipeline) {
        runCatching { audioManager.setSendingHandler(null) }.exceptionOrNull()
    } else {
        null
    }

/** Derives state from events (the queue snapshot is authoritative) instead of polling. */
private fun MutableStateFlow<JdaPlayerPresentation>.record(event: PlayerEvent) {
    update { current ->
        val updated = when (event) {
            is PlayerEvent.QueueChanged -> current.copy(
                activeTrack = event.snapshot.hasActiveTrack,
                paused = event.snapshot.paused,
                queueSize = event.snapshot.queue.size,
            )

            is PlayerEvent.TrackStarted -> current.copy(activeTrack = true)

            is PlayerEvent.TrackEnded -> current.copy(
                activeTrack = false,
                queueSize = if (event.queueEmpty) 0 else current.queueSize,
            )

            PlayerEvent.Stopped -> current.copy(activeTrack = false, paused = false, queueSize = 0)

            else -> current
        }
        updated.copy(revision = current.revision + 1, lastEvent = event)
    }
}

/** Identity token for one reconnect attempt; a new attempt, close or shutdown invalidates it. */
private class ReconnectAttempt {
    /**
     * Completed when the runtime consumes the gateway self leave that belongs to the session this
     * attempt closed, so the background reap can release the token once that event is accounted for.
     */
    val selfLeaveObserved = CompletableDeferred<Unit>()
}

/** Outcome of a JDA close request and whether it establishes an expected self leave. */
private data class JdaCloseOutcome(
    val failure: Throwable?,
    val expectsSelfLeave: Boolean,
)

private val LOG = LoggerFactory.getLogger(JdaGuildPlayerVoiceAdapter::class.java)

/**
 * Requests JDA to close a session it still reports, marking the resulting leave as ours when the
 * close is intentional. A session JDA already dropped is skipped instead of closed twice.
 *
 * @return the close failure and whether the leave is expected, if any.
 */
private fun requestJdaClose(
    guild: Guild,
    guildId: Long?,
    closedChannelId: Long?,
    hasLiveSession: Boolean,
    ownsSession: Boolean,
    intentional: Boolean,
): JdaCloseOutcome {
    if (!hasLiveSession) {
        LOG.info(
            "Skipping the voice close; JDA reports no live session (guild={}, channel={})",
            guildId,
            closedChannelId,
        )
        return JdaCloseOutcome(failure = null, expectsSelfLeave = false)
    }
    LOG.info(
        "Closing the player voice session (guild={}, channel={}, intentional={}, owned={})",
        guildId,
        closedChannelId,
        intentional,
        ownsSession,
    )
    val failure = runCatching { guild.audioManager.closeAudioConnection() }.exceptionOrNull()
    return JdaCloseOutcome(
        failure = failure,
        expectsSelfLeave = failure == null && intentional,
    )
}

/** Outcome of the serialized reconnect begin phase. */
private sealed interface ReconnectBegin {
    class Started(val attempt: ReconnectAttempt) : ReconnectBegin

    data class Refused(val result: JdaPlayerReconnectResult) : ReconnectBegin
}

/**
 * Long-lived voice adapter for one guild's [PlayerEngine]; the sole collector of
 * [PlayerEngine.events] and sole owner of the voice connection and audio pipeline.
 *
 * A stream/handler that observed `Ended` stays exhausted, so every connect installs a fresh
 * pipeline after a load produced an active track. [connect] refuses a session opened by another
 * voice path instead of racing it. Suspend operations run on a per-adapter serial dispatcher, so
 * guilds never share a serialization queue.
 *
 * Reconnect is split into a serialized begin (detach and close the owned session) and finish
 * (reopen once JDA confirms the close), so the serial dispatcher is never held while JDA completes
 * its asynchronous disconnect and [shutdown] can still make progress. The caller is released as
 * soon as the fresh session is open; accounting for the gateway self leave of the old session runs
 * in the background with a bounded grace, and [isReconnecting] stays true while that token lives.
 */
internal class JdaGuildPlayerVoiceAdapter(
    private val guild: Guild,
    private val engine: PlayerEngine,
    private val scope: CoroutineScope,
    serialDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val disconnectConfirmation: suspend () -> Unit = { awaitAudioDisconnect(guild) },
    /** Optional log correlation supplied by the runtime; adapter logs run off the guild gateway thread. */
    private val guildId: Long? = null,
) : AutoCloseable {

    private val serial = serialDispatcher
    private val closeRequested = AtomicBoolean(false)
    private val shutdownComplete = AtomicBoolean(false)
    private val presentationState = MutableStateFlow(JdaPlayerPresentation())
    private val eventFanOut = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = EVENT_FAN_OUT_CAPACITY)
    private val fanOutClosed = CompletableDeferred<Unit>()

    val presentation: StateFlow<JdaPlayerPresentation> = presentationState.asStateFlow()

    /** Adapter-level multicast of [PlayerEngine.events]; completes when the adapter closes. */
    val events: Flow<PlayerEvent> = channelFlow {
        val pump = launch { eventFanOut.collect { send(it) } }
        try {
            fanOutClosed.await()
        } finally {
            // A cancelled collector must never leave the pump running against a closed channel.
            withContext(NonCancellable) { pump.cancelAndJoin() }
        }
    }

    private var eventJob: Job? = null
    private var stream: ContinuousPlayerAudioStream? = null
    private var handler: JdaAudioSendHandler? = null
    private var channelId: Long? = null

    /**
     * Bumped whenever a fresh pipeline is installed. A `Stopped` disconnect only runs when no newer
     * session was installed in the meantime, so a stop never closes the session a fresh `/play` owns.
     */
    @Volatile
    private var sessionGeneration: Long = 0L

    /** Set when this adapter requests a close; the resulting self voice leave must not stop the engine. */
    private val expectedSelfLeave = AtomicBoolean(false)

    /**
     * The adapter opened the current voice session and has not confirmed it closed yet. Survives a
     * timed-out close or an unconfirmed disconnect so a retry is not mistaken for a foreign session,
     * and is dropped once JDA reports the session gone.
     */
    @Volatile
    private var ownsSession = false

    /**
     * Set once a voice operation (connect, reconnect, disconnect or stop) targets this adapter.
     * Until then JDA cannot hold a session for it, so a bare shutdown must not query the connection.
     */
    @Volatile
    private var voiceSessionRequested = false

    /** JDA can only report a session after such an operation, so a never-used adapter never queries it. */
    private val hasLiveAudioSession: Boolean
        get() = voiceSessionRequested && guild.audioManager.isConnectedOrConnecting()

    /**
     * True when this adapter owns a session JDA still reports connected or connecting. The checks
     * short-circuit, so a never-used or unowned adapter never queries JDA.
     */
    val hasLiveOwnedSession: Boolean
        get() = ownsSession && hasLiveAudioSession

    /** Bumped whenever a fresh pipeline is installed; identifies the session a voice leave belongs to. */
    val currentSessionGeneration: Long
        get() = sessionGeneration

    /** Non-null while a reconnect is between its begin and finish phases. */
    @Volatile
    private var pendingReconnect: ReconnectAttempt? = null

    private val reconnectingState = MutableStateFlow(false)

    /** Emits true while a reconnect is in flight, so idle-leave timers can be cancelled. */
    val reconnecting: StateFlow<Boolean> = reconnectingState.asStateFlow()

    /**
     * True while an explicit reconnect is closing the old session, reopening the new one, or still
     * accounting for the old session's gateway self leave in the background.
     */
    val isReconnecting: Boolean
        get() = pendingReconnect != null

    init {
        eventJob = scope.launch {
            try {
                engine.events.collect { event ->
                    presentationState.record(event)
                    // Disconnect before the fan-out: a fresh load that reacts to this stop must never
                    // install a session that this stale stop then closes.
                    if (event is PlayerEvent.Stopped) {
                        try {
                            disconnectAfterStopped()
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (error: Exception) {
                            LOG.warn("Could not disconnect the player after a stop event", error)
                        }
                    }
                    eventFanOut.emit(event)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LOG.warn("The player event collection failed", error)
            }
        }
    }

    /** @return `false` when another voice path owns the session or the adapter is closing. */
    suspend fun connect(channel: VoiceChannel): Boolean =
        connectResult(channel) == JdaVoiceConnectResult.CONNECTED

    /** Distinguishes a refusal caused by our own reconnect in flight from a foreign session. */
    suspend fun connectResult(channel: VoiceChannel): JdaVoiceConnectResult {
        if (closeRequested.get()) return JdaVoiceConnectResult.CLOSING
        return withContext(serial) { connectLocked(channel) }
    }

    /**
     * Kord parity: leave the owned session, wait for JDA to confirm the disconnect, then rejoin and
     * reinstall audio while the engine keeps its track, queue and paused position untouched.
     */
    suspend fun reconnect(channel: VoiceChannel): JdaPlayerReconnectResult {
        if (closeRequested.get()) return JdaPlayerReconnectResult.NotConnected
        return when (val begin = withContext(serial) { beginReconnect() }) {
            is ReconnectBegin.Refused -> begin.result
            is ReconnectBegin.Started -> finishReconnect(begin.attempt, channel)
        }
    }

    suspend fun disconnect() {
        if (closeRequested.get()) return
        withContext(serial) {
            if (!closeRequested.get()) {
                voiceSessionRequested = true
                clearPendingReconnect()
                disconnectLocked(intentional = true)
            }
        }
    }

    /**
     * Disconnects only when the engine stayed idle, so a fresh load that raced a stop keeps the
     * session the coordinator is about to reuse.
     */
    suspend fun disconnectIfIdle() {
        if (closeRequested.get()) return
        withContext(serial) {
            if (closeRequested.get()) return@withContext
            if (pendingReconnect != null) return@withContext
            if (!VoiceSessionGuards.stayedIdle(engine.snapshot())) return@withContext
            voiceSessionRequested = true
            clearPendingReconnect()
            disconnectLocked(intentional = true)
        }
    }

    /**
     * True once for a voice leave this adapter requested itself (an explicit disconnect, a stop or a
     * reconnect closing its old session); the runtime must not stop the engine for it. A reconnect
     * close also releases its background token so the reap stops waiting for this event.
     */
    fun consumeExpectedSelfLeave(): Boolean {
        val attempt = pendingReconnect
        if (attempt != null) {
            expectedSelfLeave.set(false)
            attempt.selfLeaveObserved.complete(Unit)
            LOG.info(
                "The self voice leave belongs to the reconnect (guild={}, channel={})",
                guildId,
                channelId,
            )
            return true
        }
        val expected = expectedSelfLeave.getAndSet(false)
        LOG.info(
            "Handling the bot's self voice leave (guild={}, channel={}, expected={})",
            guildId,
            channelId,
            expected,
        )
        return expected
    }

    /**
     * Closes the session a `Stopped` event belongs to. Skipped when a newer pipeline was installed or
     * the engine is live again, so a fresh load keeps its voice session.
     */
    private suspend fun disconnectAfterStopped() {
        val generation = sessionGeneration
        withContext(serial) {
            if (pendingReconnect != null) return@withContext
            val applies = VoiceSessionGuards.stoppedDisconnectApplies(
                requestedGeneration = generation,
                currentGeneration = sessionGeneration,
                closing = closeRequested.get(),
                presentation = presentationState.value,
            )
            if (!applies) return@withContext
            voiceSessionRequested = true
            clearPendingReconnect()
            disconnectLocked(intentional = true)
        }
    }

    /** Full teardown; use this instead of [close] when the JDA session must close. */
    suspend fun shutdown() {
        if (!shutdownComplete.compareAndSet(false, true)) return
        closeRequested.set(true)
        eventJob?.cancel()
        eventJob = null
        fanOutClosed.complete(Unit)
        withTimeoutOrNull(CLOSE_TIMEOUT_MILLIS) {
            withContext(serial) {
                clearPendingReconnect()
                disconnectLocked()
            }
        }
    }

    /**
     * Invalidates the in-flight reconnect attempt, if any. Its finish phase treats a missing token
     * as aborted and stops waiting for the self leave immediately.
     */
    private fun clearPendingReconnect() {
        val attempt = pendingReconnect ?: return
        pendingReconnect = null
        reconnectingState.value = false
        attempt.selfLeaveObserved.complete(Unit)
    }

    private fun connectLocked(channel: VoiceChannel): JdaVoiceConnectResult {
        if (closeRequested.get()) return JdaVoiceConnectResult.CLOSING
        voiceSessionRequested = true
        val refusal = when {
            pendingReconnect != null -> {
                LOG.warn(
                    "Refusing to connect while a voice reconnect is still closing the old session, " +
                        "guild={}, channel={}, owned={}, connected={}",
                    guildId,
                    channel.idLong,
                    ownsSession,
                    guild.audioManager.isConnectedOrConnecting(),
                )
                JdaVoiceConnectResult.RECONNECTING
            }

            VoiceSessionGuards.isForeignSession(ownsSession, guild.audioManager.isConnectedOrConnecting()) -> {
                LOG.warn(
                    "Refusing to take over a voice session owned by another voice path; " +
                        "disconnect it before using the real player, guild={}, channel={}, owned={}, connected={}",
                    guildId,
                    channel.idLong,
                    ownsSession,
                    guild.audioManager.isConnectedOrConnecting(),
                )
                JdaVoiceConnectResult.FOREIGN_SESSION
            }

            else -> null
        }
        if (refusal != null) return refusal

        val sameChannelSession =
            channelId == channel.idLong && ownsSession && guild.audioManager.isConnectedOrConnecting()
        if (sameChannelSession) {
            // Keep the connection; only the exhausted pipeline is replaced.
            releasePipeline()
        } else {
            disconnectLocked()
        }

        installPipeline(channel.idLong)
        return try {
            guild.audioManager.setSendingHandler(requireNotNull(handler))
            if (!sameChannelSession) {
                guild.audioManager.openAudioConnection(channel)
            }

            // A queued close() may have won; never leave the stale session installed.
            if (closeRequested.get()) {
                disconnectLocked()
            }
            JdaVoiceConnectResult.CONNECTED
        } catch (error: Throwable) {
            disconnectLocked()
            throw error
        }
    }

    private fun beginReconnect(): ReconnectBegin {
        val refusal = reconnectRefusal()
        if (refusal != null) return ReconnectBegin.Refused(refusal)
        val attempt = ReconnectAttempt()
        pendingReconnect = attempt
        reconnectingState.value = true
        voiceSessionRequested = true
        return try {
            // The close is ours, so the gateway self leave it produces must not stop the engine.
            closeVoiceSession(intentional = true)
            ReconnectBegin.Started(attempt)
        } catch (error: Throwable) {
            clearPendingReconnect()
            throw error
        }
    }

    /** @return the refusal to report, or `null` when the owned session can be closed and reopened. */
    private fun reconnectRefusal(): JdaPlayerReconnectResult? {
        val refusal = when {
            closeRequested.get() -> JdaPlayerReconnectResult.NotConnected
            pendingReconnect != null -> JdaPlayerReconnectResult.InProgress
            !ownsSession -> if (guild.audioManager.isConnectedOrConnecting()) {
                JdaPlayerReconnectResult.ForeignSession
            } else {
                JdaPlayerReconnectResult.NotConnected
            }

            // Kord parity: reconnect never falls back to connect when JDA has no live session.
            !guild.audioManager.isConnectedOrConnecting() -> JdaPlayerReconnectResult.NotConnected
            else -> null
        }
        if (refusal == JdaPlayerReconnectResult.InProgress) {
            LOG.warn(
                "Refusing to reconnect while another reconnect is still closing the old session " +
                    "(guild={}, channel={})",
                guildId,
                channelId,
            )
        }
        if (refusal == JdaPlayerReconnectResult.ForeignSession) {
            LOG.warn(
                "Refusing to reconnect a voice session owned by another voice path (guild={}, channel={})",
                guildId,
                channelId,
            )
        }
        if (refusal == JdaPlayerReconnectResult.NotConnected && ownsSession &&
            !guild.audioManager.isConnectedOrConnecting()
        ) {
            // JDA no longer reports our session, so the ownership is stale and must not mask a
            // later foreign session.
            ownsSession = false
        }
        return refusal
    }

    private suspend fun finishReconnect(
        attempt: ReconnectAttempt,
        channel: VoiceChannel,
    ): JdaPlayerReconnectResult = try {
        val confirmed = withTimeoutOrNull(CLOSE_TIMEOUT_MILLIS) { disconnectConfirmation() } != null
        val result = withContext(serial) { completeReconnect(attempt, channel, confirmed) }
        if (result == JdaPlayerReconnectResult.Reconnected) {
            // The caller already has its Reconnected once the fresh session is open. The close
            // confirmation only observes JDA's audio state; its gateway self leave can arrive after
            // that, so the token is kept alive off this caller for a bounded grace period.
            scope.launch {
                withTimeoutOrNull(SELF_LEAVE_GRACE_MILLIS) {
                    attempt.selfLeaveObserved.await()
                }
                withContext(NonCancellable + serial) {
                    if (pendingReconnect === attempt) {
                        clearPendingReconnect()
                        // Release any expectation still pending so it cannot swallow a later genuine
                        // external leave: a gateway leave is set aside only when the owned session is
                        // still live at the runtime's deferred recheck, never merely because it is
                        // live at dispatch.
                        expectedSelfLeave.set(false)
                    }
                }
            }
        } else {
            withContext(NonCancellable + serial) {
                if (pendingReconnect === attempt) clearPendingReconnect()
            }
        }
        result
    } catch (error: Throwable) {
        // Any failure must release this attempt's token, or later reconnects stay blocked as InProgress.
        withContext(NonCancellable + serial) {
            if (pendingReconnect === attempt) clearPendingReconnect()
        }
        throw error
    }

    private fun completeReconnect(
        attempt: ReconnectAttempt,
        channel: VoiceChannel,
        confirmed: Boolean,
    ): JdaPlayerReconnectResult {
        // close() only sets the fast abort flag; disconnect() and shutdown() clear the token, which
        // marks this attempt aborted. A successful reopen keeps the token until its self leave is
        // accounted for, so the finish phase clears it.
        val aborted = pendingReconnect !== attempt
        return when {
            aborted || closeRequested.get() -> {
                if (!aborted) clearPendingReconnect()
                JdaPlayerReconnectResult.NotConnected
            }

            !confirmed -> {
                clearPendingReconnect()
                LOG.warn("Timed out waiting for the old JDA voice connection to close")
                JdaPlayerReconnectResult.TimedOut
            }

            else -> {
                // Drop ownership before opening: pipeline construction can throw before
                // installPipeline reclaims it, so a failed reopen must not look owned.
                ownsSession = false
                installPipeline(channel.idLong)
                try {
                    guild.audioManager.setSendingHandler(requireNotNull(handler))
                    guild.audioManager.openAudioConnection(channel)
                    if (closeRequested.get()) {
                        disconnectLocked()
                        JdaPlayerReconnectResult.NotConnected
                    } else {
                        JdaPlayerReconnectResult.Reconnected
                    }
                } catch (error: Throwable) {
                    disconnectLocked()
                    throw error
                }
            }
        }
    }

    /** Installs a fresh pipeline and claims the session before JDA opens it. */
    private fun installPipeline(targetChannelId: Long) {
        val audioStream = engine.audioStream()
        try {
            handler = JdaAudioSendHandler.continuous(audioStream)
        } catch (error: Throwable) {
            audioStream.close()
            throw error
        }
        stream = audioStream
        channelId = targetChannelId
        ownsSession = true
        sessionGeneration += 1
        // A reconnect keeps its own close expected until the gateway reports that leave; a plain
        // connect must never inherit a stale expectation.
        if (pendingReconnect == null) expectedSelfLeave.set(false)
    }

    private fun releasePipeline() {
        val handlerToClose = handler
        val streamToClose = stream
        handler = null
        stream = null
        channelId = null
        try {
            handlerToClose?.close()
        } finally {
            streamToClose?.close()
        }
    }

    private fun disconnectLocked(intentional: Boolean = false) {
        if (!ownsSession && hasLiveAudioSession) {
            LOG.info(
                "Reclaiming a live voice session this adapter does not own " +
                    "(guild={}, channel={}, intentional={})",
                guildId,
                channelId,
                intentional,
            )
        }
        try {
            closeVoiceSession(intentional)
        } finally {
            // Keep ownership while JDA still reports the session: an unconfirmed close must stay ours
            // so a later connect retries it instead of being refused as a foreign session.
            if (!hasLiveAudioSession) ownsSession = false
        }
    }

    /**
     * Closes the pipeline and requests JDA's close; the voice disconnect completes asynchronously.
     * Each step is isolated so a failure still releases the handler, the slot and the stream.
     */
    private fun closeVoiceSession(intentional: Boolean = false) {
        val closedChannelId = channelId
        val handlerToClose = handler
        val streamToClose = stream
        handler = null
        stream = null
        channelId = null

        val handlerFailure = runCatching { handlerToClose?.close() }.exceptionOrNull()
        val slotFailure = guild.clearSendingHandlerSlot(handlerToClose != null || streamToClose != null)
        val close = requestJdaClose(
            guild = guild,
            guildId = guildId,
            closedChannelId = closedChannelId,
            hasLiveSession = hasLiveAudioSession,
            ownsSession = ownsSession,
            intentional = intentional,
        )
        if (close.expectsSelfLeave) expectedSelfLeave.set(true)
        val streamFailure = runCatching { streamToClose?.close() }.exceptionOrNull()

        val failures = listOfNotNull(handlerFailure, slotFailure, close.failure, streamFailure)
        val primary = failures.firstOrNull() ?: return
        failures.drop(1).forEach(primary::addSuppressed)
        throw primary
    }

    /** Fast signal; use [shutdown] to await JDA cleanup. */
    override fun close() {
        closeRequested.set(true)
        eventJob?.cancel()
        eventJob = null
        fanOutClosed.complete(Unit)
    }
}
