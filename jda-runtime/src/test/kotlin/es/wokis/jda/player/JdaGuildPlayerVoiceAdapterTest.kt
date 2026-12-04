package es.wokis.jda.player

import es.wokis.jda.voice.JdaAudioSendHandler
import es.wokis.player.engine.audio.PlayerAudioState
import es.wokis.player.engine.event.PlayerEvent
import es.wokis.player.engine.model.PlayerSnapshot
import es.wokis.player.engine.model.PlayerTrack
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
internal class JdaGuildPlayerVoiceAdapterTest : PlayerVoiceAdapterTestSupport() {

    @Test
    fun `Given a guild voice channel When connect runs Then the existing send handler is installed`() = runTest {
        val fixture = voiceFixture()

        fixture.adapter.connect(fixture.channel)

        assertNotNull(fixture.installedHandler)
        assertTrue(fixture.installedHandler is JdaAudioSendHandler)
        verify(exactly = 1) { fixture.audioManager.openAudioConnection(fixture.channel) }
    }

    @Test
    fun `Given a connected adapter When disconnect runs Then handler and stream are closed`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)
        val handler = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler

        fixture.adapter.disconnect()

        assertFalse(handler.canProvide(), "the adapter must close the send handler")
        verify(exactly = 1) { fixture.audioManager.setSendingHandler(null) }
        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
        assertTrue(fixture.stream.closeCalls >= 1)
    }

    @Test
    fun `Given a connected adapter When close signals Then JDA cleanup waits for shutdown`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)

        fixture.adapter.close()

        // Then: close is only the fast signal and does not touch JDA.
        verify(exactly = 0) { fixture.audioManager.setSendingHandler(null) }
        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }

        fixture.adapter.shutdown()

        verify(exactly = 1) { fixture.audioManager.setSendingHandler(null) }
        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
    }

    @Test
    fun `Given an active adapter When the engine emits stopped Then the voice connection disconnects`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)

        fixture.events.emit(PlayerEvent.Stopped)
        advanceUntilIdle()

        verify(exactly = 1) { fixture.audioManager.setSendingHandler(null) }
        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
    }

    @Test
    fun `Given an adapter When shutdown runs Then its event collector no longer reacts`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)
        fixture.adapter.shutdown()

        fixture.events.emit(PlayerEvent.Stopped)
        advanceUntilIdle()

        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
    }

    @Test
    fun `Given concurrent connect disconnect and close When settled Then no handler or stream is leaked`() {
        repeat(25) { iteration ->
            val fixture = realThreadVoiceFixture()
            val gate = CountDownLatch(1)
            val threads = listOf(
                Thread({
                    gate.await()
                    runBlocking { fixture.adapter.connect(fixture.channel) }
                }, "connect-$iteration"),
                Thread({
                    gate.await()
                    runBlocking { fixture.adapter.disconnect() }
                }, "disconnect-$iteration"),
                Thread({
                    gate.await()
                    fixture.adapter.close()
                }, "close-$iteration"),
                Thread({
                    gate.await()
                    runBlocking { fixture.adapter.shutdown() }
                }, "shutdown-$iteration"),
            )
            threads.forEach { it.start() }
            gate.countDown()
            threads.forEach { it.join(5_000) }
            try {
                assertTrue(threads.none { it.isAlive }, "iteration $iteration: a race thread did not finish")
                assertNull(fixture.installedHandler, "iteration $iteration: a losing handler stayed installed")
                assertTrue(
                    fixture.streams.all { it.closeCalls > 0 },
                    "iteration $iteration: a created stream was leaked",
                )
            } finally {
                fixture.dispose()
            }
        }
    }

    @Test
    fun `Given a drained handler When play connects again Then install a fresh live pipeline`() = runTest {
        // Given: the first connection observed the natural end of playback, exhausting its handler.
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        val drained = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
        fixture.stream.nextState = PlayerAudioState.Ended
        assertFalse(drained.canProvide(), "an Ended stream must exhaust the old handler")

        val connected = fixture.adapter.connect(fixture.channel)

        assertTrue(connected)
        val fresh = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
        assertNotSame(drained, fresh, "a drained handler must never be reused")
        assertTrue(fresh.canProvide(), "the fresh handler must be able to send audio again")
        verify(exactly = 1) { fixture.audioManager.openAudioConnection(fixture.channel) }
        assertTrue(fixture.streams.size >= 2)
        assertTrue(fixture.streams.first().closeCalls > 0, "the drained stream must be released")
    }

    @Test
    fun `Given a newer session installed When a stale stopped arrives Then keep the fresh voice session`() = runTest {
        // Given: a live session owned by the adapter, and a fresh connect queued on the serial dispatcher.
        val fixture = voiceFixture(serialDispatcherOverride = StandardTestDispatcher(testScheduler))
        val received = mutableListOf<PlayerEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.adapter.events.collect { received += it }
        }
        runCurrent()
        launch(start = CoroutineStart.UNDISPATCHED) { fixture.adapter.connect(fixture.channel) }
        runCurrent()
        assertNotNull(fixture.installedHandler)
        clearMocks(fixture.audioManager, answers = false)
        fixture.order.clear()

        // The fresh connect is queued but has not installed its pipeline yet (generation is still old).
        val fresh = launch(start = CoroutineStart.UNDISPATCHED) { fixture.adapter.connect(fixture.channel) }

        // When: a stale Stopped is collected before that connect installs, then both run in order.
        assertTrue(fixture.events.tryEmit(PlayerEvent.Stopped))
        runCurrent()

        // Then: the connect installs a newer generation and the stale stop must not close it.
        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        assertEquals(emptyList<String>(), fixture.order, "the stale stop must not close or reopen the fresh session")
        assertNotNull(fixture.installedHandler, "the fresh pipeline must stay installed")
        assertTrue((requireNotNull(fixture.installedHandler) as JdaAudioSendHandler).canProvide())
        assertTrue(fixture.streams.size >= 2, "the fresh connect must install a new stream")
        assertEquals(listOf<PlayerEvent>(PlayerEvent.Stopped), received, "the stop must still be fanned out")
        fresh.join()
    }

    @Test
    fun `Given a stopped event disconnected the session When the self leave is consumed Then it reports once`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)

        fixture.events.emit(PlayerEvent.Stopped)
        advanceUntilIdle()

        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
        assertTrue(fixture.adapter.consumeExpectedSelfLeave(), "the adapter's own close must be reported once")
        assertFalse(fixture.adapter.consumeExpectedSelfLeave(), "a consumed self leave must not repeat")
    }

    @Test
    fun `Given a fresh load raced a stop When disconnectIfIdle runs Then keep the live session`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)
        every { fixture.engine.snapshot() } returns PlayerSnapshot(hasActiveTrack = true)

        fixture.adapter.disconnectIfIdle()

        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        assertNotNull(fixture.installedHandler, "an active track must keep the fresh voice session")
    }

    @Test
    fun `Given a queued track raced a stop When disconnectIfIdle runs Then keep the live session`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)
        every { fixture.engine.snapshot() } returns PlayerSnapshot(
            queue = listOf(PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")),
        )

        fixture.adapter.disconnectIfIdle()

        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        assertNotNull(fixture.installedHandler)
    }

    @Test
    fun `Given an idle engine When disconnectIfIdle runs Then close the session`() = runTest {
        val fixture = voiceFixture()
        fixture.adapter.connect(fixture.channel)
        clearMocks(fixture.audioManager, answers = false)
        every { fixture.engine.snapshot() } returns PlayerSnapshot()

        fixture.adapter.disconnectIfIdle()

        verify(exactly = 1) { fixture.audioManager.closeAudioConnection() }
        assertNull(fixture.installedHandler, "an idle engine must release the voice session")
    }
}
