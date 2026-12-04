package es.wokis.jda.player

import es.wokis.jda.voice.JdaAudioSendHandler
import es.wokis.jda.voice.JdaSelfVoiceStateListener
import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.audio.ContinuousPlayerAudioStream
import es.wokis.player.engine.audio.PlayerAudioState
import es.wokis.player.engine.event.PlayerEvent
import es.wokis.player.engine.model.PlayerSnapshot
import es.wokis.player.engine.model.PlayerTrack
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.audio.AudioSendHandler
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.SelfUser
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent
import net.dv8tion.jda.api.managers.AudioManager
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Regression coverage for the zombie voice session left behind by a reconnect and for a late self
 * leave: a completed reconnect must survive the stale `VoiceStateUpdate`, and an unconfirmed close
 * must never turn into an unowned-but-connected session that disconnect and a later `/play` cannot
 * recover from.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JdaVoiceReconnectZombieRegressionTest : PlayerVoiceAdapterTestSupport() {

    @Test
    fun `Given a completed reconnect When a late self leave event arrives Then keep the engine queue and live session`() = runTest {
        val fixture = ReconnectRuntimeFixture(testScheduler)
        try {
            // Given: a live session whose reconnect already reopened and installed a fresh pipeline.
            assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")
            val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
            runCurrent()
            val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
            assertTrue(adapter.isReconnecting, "the reconnect must still be accounting for its self leave")
            val freshPipeline = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
            assertTrue(freshPipeline.canProvide(), "the reconnect must install a live pipeline")
            val queueBeforeLeave = fixture.engine.snapshot().queue
            val opensBeforeLeave = fixture.openCount
            assertTrue(queueBeforeLeave.isNotEmpty(), "the fixture must keep a queue to preserve")
            clearMocks(fixture.audioManager, answers = false)

            // When: JDA delivers the late self leave produced by the old session of the reconnect.
            fixture.listener.onGuildVoiceUpdate(fixture.selfLeaveEvent())
            awaitReconnectTokenReleased(adapter)

            // Then: the stale leave must not stop the engine, wipe the queue, or close the fresh session.
            assertEquals(
                JdaPlayerReconnectResult.Reconnected,
                reconnect.await(),
                "the self leave must complete the reconnect, not abort it",
            )
            assertFalse(adapter.isReconnecting, "the accounted self leave must release the reconnect token")
            assertEquals(0, fixture.engine.stopCalls, "a late self leave must not stop the engine and wipe its queue")
            assertEquals(queueBeforeLeave, fixture.engine.snapshot().queue, "the queue must be preserved")
            assertTrue(fixture.connected, "the reconnected voice session must stay alive")
            assertSame(freshPipeline, fixture.installedHandler, "the fresh pipeline must stay installed")
            assertEquals(opensBeforeLeave, fixture.openCount, "the late leave must not reopen the session")
            verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `Given a foreign live session When disconnect runs Then force the close and do not claim ownership`() = runTest {
        // Given: JDA reports a live session this adapter never opened.
        val fixture = voiceFixture(initiallyConnected = true)
        assertEquals(
            JdaPlayerReconnectResult.ForeignSession,
            fixture.adapter.reconnect(fixture.channel),
            "the setup must classify the session as foreign",
        )
        clearMocks(fixture.audioManager, answers = false)

        // When: the runtime asks the adapter to disconnect it.
        fixture.adapter.disconnect()

        // Then: the forced close is attempted and reported as our own leave. Ownership is pinned
        // through observable behavior only: the next connect must recover the session and open it
        // exactly once instead of being refused as foreign.
        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
        assertTrue(
            fixture.adapter.consumeExpectedSelfLeave(),
            "the forced foreign close must mark the self leave as expected",
        )
        assertEquals(
            ConnectionStatus.NOT_CONNECTED,
            fixture.currentConnectionStatus(),
            "the forced close must reach JDA",
        )
        clearMocks(fixture.audioManager, answers = false)

        // And: the next `/play` must no longer be refused as foreign.
        assertTrue(fixture.adapter.connect(fixture.channel), "connect must recover after the forced foreign close")
        verify(exactly = 1) { fixture.audioManager.openAudioConnection(fixture.channel) }
        assertNotNull(fixture.installedHandler, "the recovered session must install a pipeline")
    }

    @Test
    fun `Given a timed out reconnect When user disconnects and JDA never confirms Then retry cleans up and play connects`() = runTest {
        // Given: an owned session whose reconnect close is never confirmed by JDA.
        val fixture = voiceFixture()
        fixture.deferDisconnect = true
        fixture.disconnectConfirmation = { awaitCancellation() }
        fixture.adapter.connect(fixture.channel)
        val timedOut = async { fixture.adapter.reconnect(fixture.channel) }
        // The confirmation timeout is virtual time; once it elapses the reconnect token is reaped in
        // the background, so poll the observable flag instead of sleeping on a wall clock.
        advanceUntilIdle()
        awaitReconnectTokenReleased(fixture.adapter)

        assertEquals(
            JdaPlayerReconnectResult.TimedOut,
            timedOut.await(),
            "the fixture must leave an unconfirmed, still-connected session",
        )
        assertEquals(
            ConnectionStatus.CONNECTED,
            fixture.currentConnectionStatus(),
            "JDA must still report the timed-out connection",
        )
        clearMocks(fixture.audioManager, answers = false)
        fixture.order.clear()

        // When: the user disconnects and the cleanup is retried while JDA never confirms.
        fixture.adapter.disconnect()
        fixture.adapter.disconnect()

        // Then: both attempts still reach JDA (no dropped refs) and the retry is reported as our leave.
        assertEquals(
            2,
            fixture.order.count { it == "close" },
            "every disconnect retry must still close the unconfirmed session: ${fixture.order}",
        )
        assertTrue(
            fixture.adapter.consumeExpectedSelfLeave(),
            "the unconfirmed close must be reported as our own leave",
        )
        clearMocks(fixture.audioManager, answers = false)

        // And: the next `/play` must recover the zombie instead of failing as foreign.
        assertTrue(
            fixture.adapter.connect(fixture.channel),
            "the next play must connect after the unconfirmed disconnect",
        )
        val recovered = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
        assertTrue(recovered.canProvide(), "the recovered session must install a live pipeline")
    }

    /**
     * The adapter reaps its reconnect token in the background, bounded by its self-leave grace.
     * Polls the observable [JdaGuildPlayerVoiceAdapter.isReconnecting] flag on the test scheduler so
     * the test never sleeps and fails clearly if the token outlives the documented bound.
     */
    private fun TestScope.awaitReconnectTokenReleased(
        adapter: JdaGuildPlayerVoiceAdapter,
        timeoutMillis: Long = SELF_LEAVE_GRACE_MILLIS,
    ) {
        var elapsedMillis = 0L
        while (adapter.isReconnecting) {
            check(elapsedMillis < timeoutMillis) {
                "the reconnect token must be reaped within ${timeoutMillis}ms"
            }
            advanceTimeBy(TOKEN_POLL_MILLIS)
            runCurrent()
            elapsedMillis += TOKEN_POLL_MILLIS
        }
    }

    /**
     * Runtime with a recording engine, so the queue preservation of a late self leave is observable
     * instead of inferred from a mocked `stop()`.
     */
    private class ReconnectRuntimeFixture(scheduler: TestCoroutineScheduler) {

        val audioManager: AudioManager = mockk()
        val channel: VoiceChannel = mockk {
            every { idLong } returns VOICE_CHANNEL_ID
            every { name } returns "General"
        }
        val guild: Guild = mockk {
            every { idLong } returns GUILD_ID
            every { audioManager } returns this@ReconnectRuntimeFixture.audioManager
        }
        val engine = RecordingPlayerEngine()
        private val factory: PlayerEngineFactory = mockk {
            every { create() } returns engine
            justRun { close() }
        }
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        val runtime = JdaPlayerRuntime(
            scope = scope,
            serialDispatcherFactory = { UnconfinedTestDispatcher(scheduler) },
        )
        val listener = JdaSelfVoiceStateListener(runtime)

        var installedHandler: AudioSendHandler? = null
            private set
        var connected = false
            private set
        var openCount = 0
            private set

        private val handlerSlot = slot<AudioSendHandler>()

        init {
            mockkObject(PlayerEngines)
            every { PlayerEngines.factory(any()) } returns factory
            every { audioManager.setSendingHandler(capture(handlerSlot)) } answers {
                installedHandler = handlerSlot.captured
            }
            every { audioManager.setSendingHandler(null) } answers { installedHandler = null }
            every { audioManager.isConnected } answers { connected }
            every { audioManager.connectionStatus } answers {
                if (connected) ConnectionStatus.CONNECTED else ConnectionStatus.NOT_CONNECTED
            }
            every { audioManager.openAudioConnection(channel) } answers {
                openCount += 1
                connected = true
            }
            every { audioManager.closeAudioConnection() } answers { connected = false }
        }

        /** A self leave exactly as JDA reports the close of the reconnect's old session. */
        fun selfLeaveEvent(): GuildVoiceUpdateEvent {
            val selfUser: SelfUser = mockk { every { idLong } returns SELF_USER_ID }
            val jda: JDA = mockk()
            every { jda.selfUser } returns selfUser
            val member: Member = mockk { every { idLong } returns SELF_USER_ID }
            val leftChannel: AudioChannelUnion = mockk()
            val event: GuildVoiceUpdateEvent = mockk()
            every { event.member } returns member
            every { event.jda } returns jda
            every { event.channelJoined } returns null
            every { event.channelLeft } returns leftChannel
            every { event.guild } returns guild
            return event
        }

        fun close() {
            scope.cancel()
            unmockkObject(PlayerEngines)
        }
    }

    /** Real engine state so "queue preserved" means the queue is still there, not a stubbed snapshot. */
    private class RecordingPlayerEngine : PlayerEngine {

        private val currentTrack = PlayerTrack(identifier = "current", title = "Current", author = "Artist")
        private val queuedTrack = PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")
        private var state = PlayerSnapshot(
            current = currentTrack,
            queue = listOf(queuedTrack),
            hasActiveTrack = true,
        )

        override val events = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 8)

        var stopCalls = 0
            private set

        override suspend fun stop(): Boolean {
            stopCalls += 1
            state = PlayerSnapshot()
            events.emit(PlayerEvent.Stopped)
            return true
        }

        override fun snapshot(): PlayerSnapshot = state

        override fun isPaused(): Boolean = state.paused

        override fun isQueueEmpty(): Boolean = state.queue.isEmpty()

        override fun audioStream(): ContinuousPlayerAudioStream = RecordingStream()

        override fun close() = Unit

        override suspend fun loadAndPlay(url: String, addToFront: Boolean): Nothing = unsupported()

        override suspend fun loadAndPlayMultiple(tracks: List<String>): Nothing = unsupported()

        override suspend fun loadAndPlayMultipleWithCustomName(tracks: List<String>, customName: String): Nothing =
            unsupported()

        override suspend fun loadAndPlayTts(message: String, customName: String?): Nothing = unsupported()

        override suspend fun playRadio(radioName: String, radioUrl: String, customFavicon: String): Nothing =
            unsupported()

        override suspend fun pause(): Nothing = unsupported()

        override suspend fun resume(): Nothing = unsupported()

        override suspend fun skip(): Nothing = unsupported()

        override suspend fun shuffle(): Nothing = unsupported()

        override suspend fun moveTrackToNext(searchTerm: String): Nothing = unsupported()

        private fun unsupported(): Nothing = error("not used by the reconnect regression")
    }

    private class RecordingStream : ContinuousPlayerAudioStream {
        override fun next(): PlayerAudioState = PlayerAudioState.PausedSilence

        override fun close() = Unit
    }

    private companion object {
        private const val GUILD_ID = 42L
        private const val VOICE_CHANNEL_ID = 45L
        private const val SELF_USER_ID = 100L

        /** Mirrors the adapter's private self-leave grace; the token must never outlive it. */
        private const val SELF_LEAVE_GRACE_MILLIS = 2_000L

        /** Scheduler step used to poll the observable reconnect token without sleeping. */
        private const val TOKEN_POLL_MILLIS = 50L
    }
}
