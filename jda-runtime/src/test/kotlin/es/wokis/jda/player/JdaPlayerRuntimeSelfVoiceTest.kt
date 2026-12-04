package es.wokis.jda.player

import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.audio.ContinuousPlayerAudioStream
import es.wokis.player.engine.audio.PlayerAudioState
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
 * Kord parity for a self voice disconnect: leaving voice stops the guild engine and drops its voice
 * session, an explicit reconnect is left untouched, and a guild without a player is a no-op.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JdaPlayerRuntimeSelfVoiceTest {

    @Test
    fun `Given a live guild session When the bot leaves voice Then stop the engine and disconnect`() = runTest {
        val fixture = SelfVoiceFixture(testScheduler)
        try {
            assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")

            fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
            advanceUntilIdle()

            coVerify(exactly = 1) { fixture.engine.stop() }
            verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
            assertFalse(fixture.connected, "the voice session must be dropped after the self disconnect")
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `Given the engine fails to stop When the bot leaves voice Then the adapter still disconnects`() = runTest {
        val fixture = SelfVoiceFixture(testScheduler, stopFailure = IllegalStateException("engine stop failed"))
        try {
            assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel), "the fixture must own a session")

            fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
            advanceUntilIdle()

            coVerify(exactly = 1) { fixture.engine.stop() }
            verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
            assertFalse(fixture.connected, "a failed stop must not keep the voice session open")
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
    fun `Given our own voice close already stopped the engine When the leave is reported again Then do not stop twice`() =
        runTest {
            val fixture = SelfVoiceFixture(testScheduler)
            try {
                assertTrue(
                    fixture.runtime.connect(fixture.guild, fixture.channel),
                    "the fixture must own a session",
                )

                // Our own leave: stop the engine and close the session through the adapter.
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                advanceUntilIdle()
                coVerify(exactly = 1) { fixture.engine.stop() }
                verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }

                // When: JDA reports the same self leave again, it is our own expected close.
                fixture.runtime.handleSelfVoiceDisconnected(fixture.guild)
                advanceUntilIdle()

                // Then: the consumed self leave must not stop a fresh engine state twice.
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
            every { audioManager.closeAudioConnection() } answers { connected = false }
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
    }
}
