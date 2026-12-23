package es.wokis.jda.player

import es.wokis.jda.voice.JdaAudioSendHandler
import es.wokis.player.engine.model.PlayerSnapshot
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression coverage for the radio-stop -> reconnect zombie at the adapter seam:
 *
 * - an idle leave (`disconnectIfIdle`) must skip while the reconnect token is alive, including the
 *   grace period after a completed reopen;
 * - a connect during our own pending reconnect is reported as `RECONNECTING`, never as a foreign
 *   refusal, and never touches the session;
 * - a genuinely foreign live session still reports `FOREIGN_SESSION` and stays untouched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JdaGuildPlayerVoiceAdapterReconnectIdleLeaveTest : PlayerVoiceAdapterTestSupport() {

    @Test
    fun `Given a reconnect waiting for close confirmation When disconnectIfIdle runs Then keep the session and token`() =
        runTest {
            // Given: a reconnect is parked on JDA's close confirmation.
            val gate = CompletableDeferred<Unit>()
            val fixture = voiceFixture()
            fixture.disconnectConfirmation = { gate.await() }
            fixture.adapter.connect(fixture.channel)
            every { fixture.engine.snapshot() } returns PlayerSnapshot()
            fixture.order.clear()
            val reconnect = async { fixture.adapter.reconnect(fixture.channel) }
            runCurrent()
            assertTrue(fixture.adapter.isReconnecting, "the fixture must have a reconnect in flight")
            clearMocks(fixture.audioManager, answers = false)

            // When: an idle leave asks to disconnect.
            fixture.adapter.disconnectIfIdle()

            // Then: the reconnect token and the session lifecycle stay untouched.
            assertTrue(fixture.adapter.isReconnecting, "an idle leave must not clear the reconnect token")
            assertTrue(fixture.adapter.reconnecting.value, "the reconnect intent must stay observable")
            verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
            verify(exactly = 0) { fixture.audioManager.setSendingHandler(null) }

            // And: the reconnect still owns the finish and installs its fresh pipeline.
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
            assertNotNull(fixture.installedHandler, "the reconnect must install its fresh pipeline")
        }

    @Test
    fun `Given a completed reconnect grace token When disconnectIfIdle runs Then keep the fresh session`() = runTest {
        // Given: a reconnect reopened the session and still accounts for its gateway self leave.
        val fixture = voiceFixture()
        fixture.disconnectConfirmation = { fixture.order += "confirmed" }
        fixture.adapter.connect(fixture.channel)
        assertEquals(
            JdaPlayerReconnectResult.Reconnected,
            fixture.adapter.reconnect(fixture.channel),
        )
        assertTrue(fixture.adapter.isReconnecting, "the completed reconnect must keep its grace token")
        every { fixture.engine.snapshot() } returns PlayerSnapshot()
        clearMocks(fixture.audioManager, answers = false)

        // When: an idle leave asks to disconnect during that grace.
        fixture.adapter.disconnectIfIdle()

        // Then: the fresh session and token stay alive.
        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        assertNotNull(fixture.installedHandler, "the fresh reconnect pipeline must stay installed")
        assertTrue(fixture.adapter.isReconnecting, "an idle leave must not release the grace token")

        // And: the token still accounts for the self leave instead of dropping it.
        assertTrue(
            fixture.adapter.consumeExpectedSelfLeave(),
            "the grace token must still consume the reconnect self leave",
        )
        advanceUntilIdle()
        assertFalse(fixture.adapter.isReconnecting, "consuming the self leave releases the token")
    }

    @Test
    fun `Given a reconnect waiting for close confirmation When connect runs Then report reconnecting without touching JDA`() =
        runTest {
            // Given: our own reconnect is mid-flight and closed the old pipeline.
            val gate = CompletableDeferred<Unit>()
            val fixture = voiceFixture()
            fixture.disconnectConfirmation = { gate.await() }
            fixture.adapter.connect(fixture.channel)
            val reconnect = async { fixture.adapter.reconnect(fixture.channel) }
            runCurrent()
            clearMocks(fixture.audioManager, answers = false)

            // When: another connect is requested during the pending reconnect.
            val outcome = fixture.adapter.connectResult(fixture.channel)
            val connected = fixture.adapter.connect(fixture.channel)

            // Then: it is a self-reconnect refusal, not a foreign one, and nothing was touched.
            assertEquals(JdaVoiceConnectResult.RECONNECTING, outcome)
            assertFalse(connected)
            assertNull(fixture.installedHandler, "a refused connect must not install a pipeline")
            assertTrue(fixture.streams.size == 1, "a refused connect must not create a stream")
            verify(exactly = 0) { fixture.audioManager.openAudioConnection(any()) }
            verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
            assertTrue(fixture.adapter.isReconnecting)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
            val fresh = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
            assertTrue(fresh.canProvide(), "the pending reconnect must still install a live pipeline")
        }

    @Test
    fun `Given a foreign live session When connect runs Then report foreign and never claim it`() = runTest {
        // Given: JDA reports a live session this adapter never opened.
        val fixture = voiceFixture(initiallyConnected = true)

        // When: connect is asked for that session.
        val outcome = fixture.adapter.connectResult(fixture.channel)

        // Then: it is explicitly foreign and has no side effect on JDA or the pipeline.
        assertEquals(JdaVoiceConnectResult.FOREIGN_SESSION, outcome)
        assertFalse(fixture.adapter.isReconnecting)
        assertNull(fixture.installedHandler)
        assertTrue(fixture.streams.isEmpty(), "a foreign session must not create a stream")
        verify(exactly = 0) { fixture.audioManager.setSendingHandler(any()) }
        verify(exactly = 0) { fixture.audioManager.openAudioConnection(any()) }
        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
    }

    @Test
    fun `Given a closing adapter When connect runs Then report closing without touching JDA`() = runTest {
        // Given: the adapter received its fast close signal.
        val fixture = voiceFixture()
        fixture.adapter.close()

        // When: connect is attempted after the close request.
        val outcome = fixture.adapter.connectResult(fixture.channel)

        // Then: it is reported as closing and nothing is installed or opened.
        assertEquals(JdaVoiceConnectResult.CLOSING, outcome)
        assertNull(fixture.installedHandler)
        assertTrue(fixture.streams.isEmpty())
        verify(exactly = 0) { fixture.audioManager.openAudioConnection(any()) }
        verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
    }
}
