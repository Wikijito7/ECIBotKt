package es.wokis.jda.player

import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.audio.ContinuousPlayerAudioStream
import es.wokis.player.engine.audio.PlayerAudioState
import es.wokis.player.engine.model.PlayerSnapshot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.audio.AudioSendHandler
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import net.dv8tion.jda.api.managers.AudioManager
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * JDA 6.7.0 parity for a self voice disconnect: JDA detaches the audio connection when the voice
 * socket closes, unordered against the gateway event, so a genuine external kick still reports a
 * live session at dispatch. The runtime defers the decision and rechecks: no longer live stops the
 * guild engine and drops adapter ownership, still live ignores a stale leave, an expected close is
 * left untouched, and a guild without a player is a no-op.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JdaPlayerRuntimeSelfVoiceTest {

    @Test
    fun `Given an externally kicked session When JDA drops the audio session during the recheck Then stop the engine after it`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler)
            try {
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")
                // Given: JDA 6.7.0 dispatches the genuine kick while the audio manager still reports connected.
                assertTrue(fixture.connected, "a genuine kick still reports live at event dispatch")
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                runCurrent()

                // When: the poll window is still open and the first check still reports live, no decision may run yet.
                coVerify(exactly = 0) { fixture.engine.stop() }
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
                advanceTimeBy(RECHECK_POLL_MILLIS)
                runCurrent()
                coVerify(exactly = 0) { fixture.engine.stop() }

                // And: JDA detaches the audio session during the poll window, before a later check.
                fixture.dropAudioSessionDuringDefer()
                runCurrent()
                coVerify(exactly = 0) { fixture.engine.stop() }

                advanceTimeBy(RECHECK_BUDGET_MILLIS)
                runCurrent()
                advanceUntilIdle()

                // Then: a poll saw no live session and only now stops the engine and drops ownership.
                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 0) {
                    fixture.audioManager.closeAudioConnection()
                }
                assertFalse(fixture.connected, "the kicked session is already gone")
                fixture.connected = true
                assertFalse(
                    fixture.runtime.voiceAdapterFor(fixture.guild).hasLiveOwnedSession,
                    "the external leave must disconnect and drop ownership of the session",
                )
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given the engine fails to stop When a kicked session is rechecked Then still drop ownership after the defer`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler, stopFailure = IllegalStateException("engine stop failed"))
            try {
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                runCurrent()
                coVerify(exactly = 0) { fixture.engine.stop() }

                advanceTimeBy(RECHECK_POLL_MILLIS)
                runCurrent()
                coVerify(exactly = 0) { fixture.engine.stop() }
                fixture.dropAudioSessionDuringDefer()
                advanceTimeBy(RECHECK_BUDGET_MILLIS)
                runCurrent()
                advanceUntilIdle()

                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
                assertFalse(fixture.connected, "a failed stop must not keep a dropped session open")
                fixture.connected = true
                assertFalse(
                    fixture.runtime.voiceAdapterFor(fixture.guild).hasLiveOwnedSession,
                    "a failed stop must still let the adapter drop ownership of the session",
                )
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given a stale leave whose owned session stays live When the recheck runs Then ignore it once without a later stop`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler)
            try {
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")
                assertTrue(fixture.connected, "the fixture must model a live session at dispatch")

                // When: a stale old-session leave arrives while the fresh session stays live through every poll.
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                runCurrent()
                advanceTimeBy(RECHECK_BUDGET_MILLIS + 1L)
                runCurrent()

                // Then: the one decision at budget expiry ignores the leave and keeps the session.
                coVerify(exactly = 0) { fixture.engine.stop() }
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
                assertTrue(fixture.connected, "the live owned session must be preserved")
                assertTrue(
                    fixture.runtime.voiceAdapterFor(fixture.guild).hasLiveOwnedSession,
                    "the recheck must observe the owned session still live",
                )

                // And: that decision is not revisited after the budget without a new gateway event.
                fixture.dropAudioSessionDuringDefer()
                advanceUntilIdle()

                coVerify(exactly = 0) { fixture.engine.stop() }
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given our own close still reported live When its self leave arrives Then consume the token without deferring`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler)
            try {
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")
                // Hold JDA's close open so the gateway leave arrives while the audio session still reports live.
                fixture.holdAudioClose = true

                // Our own close: the idle-leave path stops the engine and closes the session intentionally.
                fixture.engine.stop()
                fixture.runtime.voiceAdapterFor(fixture.guild).disconnectIfIdle()
                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }

                // When: JDA reports the self leave of our own close while it still looks live.
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                runCurrent()
                // And: the audio connection drops during what would be the poll window.
                fixture.dropAudioSessionDuringDefer()
                advanceUntilIdle()

                // Then: the expected-self-leave token consumed it; the defer path never ran another stop.
                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given an explicit reconnect in flight When the bot leaves voice Then skip the engine stop and disconnect`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler)
            try {
                assertTrue(
                    fixture.runtime.connect(fixture.guild, fixture.channel),
                    "the fixture must own a session",
                )
                // Hold JDA's close confirmation so the reconnect stays between its begin and finish.
                fixture.holdConnectionOpen = true
                val reconnect = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    fixture.runtime.reconnect(fixture.guild, fixture.channel)
                }
                runCurrent()
                assertTrue(
                    fixture.runtime.voiceAdapterFor(fixture.guild).isReconnecting,
                    "the fixture must observe a reconnect in progress",
                )

                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                runCurrent()

                coVerify(exactly = 0) { fixture.engine.stop() }
                assertEquals(
                    JdaPlayerReconnectResult.InProgress,
                    fixture.runtime.reconnect(fixture.guild, fixture.channel),
                    "the in-flight reconnect must still be the one that owns the session",
                )
                reconnect.cancel()
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given our own voice close already stopped the engine When the leave is reported Then do not stop twice`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler)
            try {
                assertTrue(
                    fixture.runtime.connect(fixture.guild, fixture.channel),
                    "the fixture must own a session",
                )

                // Our own close: the idle-leave path stops the engine and closes the session intentionally.
                fixture.engine.stop()
                fixture.runtime.voiceAdapterFor(fixture.guild).disconnectIfIdle()
                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }

                // When: JDA reports the self leave produced by our own close.
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                advanceUntilIdle()

                // Then: the expected one-shot self leave must not stop the engine again.
                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given a guild without a player When the bot leaves voice Then do nothing`() = runTest {
        val fixture = SelfVoiceFixture(testScheduler)
        try {
            fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
            advanceUntilIdle()

            coVerify(exactly = 0) { fixture.engine.stop() }
            verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        } finally {
            fixture.close()
        }
    }

    private class SelfVoiceFixture(
        scheduler: TestCoroutineScheduler,
        stopFailure: Exception? = null,
    ) {
        val audioManager: AudioManager = mockk()
        val channel: VoiceChannel = mockk { every { idLong } returns VOICE_CHANNEL_ID }
        val guild: Guild = mockk { every { idLong } returns GUILD_ID }
        val engine: PlayerEngine = mockk {
            every { events } returns emptyFlow()
            every { snapshot() } returns PlayerSnapshot()
            every { audioStream() } returns FakeStream()
            if (stopFailure == null) {
                coEvery { stop() } returns true
            } else {
                coEvery { stop() } throws stopFailure
            }
            justRun { close() }
        }
        private val factory: PlayerEngineFactory = mockk {
            every { create() } returns engine
            justRun { close() }
        }
        val scope: CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        val runtime = JdaPlayerRuntime(
            scope = scope,
            serialDispatcherFactory = { UnconfinedTestDispatcher(scheduler) },
        )

        var connected = false

        /** Keeps JDA reporting a live connection so a reconnect cannot reach its finish phase. */
        var holdConnectionOpen = false

        /** Keeps JDA reporting a live connection after our own close, as during a real close handshake. */
        var holdAudioClose = false

        init {
            mockkObject(PlayerEngines)
            every { PlayerEngines.factory(any()) } returns factory
            every { guild.audioManager } returns audioManager
            every { audioManager.isConnected } answers { connected || holdConnectionOpen }
            every { audioManager.connectionStatus } answers {
                if (connected || holdConnectionOpen) ConnectionStatus.CONNECTED else ConnectionStatus.NOT_CONNECTED
            }
            every { audioManager.setSendingHandler(any<AudioSendHandler>()) } returns Unit
            every { audioManager.setSendingHandler(null) } returns Unit
            every { audioManager.openAudioConnection(channel) } answers { connected = true }
            every { audioManager.closeAudioConnection() } answers {
                if (!holdAudioClose) connected = false
            }
        }

        /**
         * Models JDA 6.7.0 detaching the audio session on voice-socket close, unordered against the
         * gateway event: callers dispatch the kick while still connected, then use this during the
         * poll window so the next check observes the session gone.
         */
        fun dropAudioSessionDuringDefer() {
            connected = false
        }

        fun close() {
            scope.cancel()
            unmockkObject(PlayerEngines)
        }
    }

    private class FakeStream : ContinuousPlayerAudioStream {
        override fun next(): PlayerAudioState = PlayerAudioState.PausedSilence

        override fun close() = Unit
    }

    private companion object {
        private const val GUILD_ID = 42L
        private const val VOICE_CHANNEL_ID = 45L

        /** Mirrors the runtime poll step inside its bounded recheck budget (~3 checks, ~300ms). */
        private const val RECHECK_POLL_MILLIS = 100L
        private const val RECHECK_BUDGET_MILLIS = 300L
    }
}
