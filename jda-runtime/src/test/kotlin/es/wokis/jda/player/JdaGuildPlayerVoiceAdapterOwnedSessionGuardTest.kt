package es.wokis.jda.player

import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins for [JdaGuildPlayerVoiceAdapter.hasLiveOwnedSession], the guard that lets the runtime ignore
 * a stale gateway self leave while a fresh owned session is still live. It is the same
 * connected-or-connecting predicate the other adapter guards use, and it must short-circuit without
 * touching JDA for a never-used adapter.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JdaGuildPlayerVoiceAdapterOwnedSessionGuardTest : PlayerVoiceAdapterTestSupport() {

    @Test
    fun `Given a never used adapter When the owned session guard runs Then return false without querying JDA`() =
        runTest {
            val fixture = voiceFixture()
            val adapter = fixture.adapter

            assertFalse(adapter.hasLiveOwnedSession, "a never-used adapter cannot own a live session")
            verify(exactly = 0) { fixture.guild.audioManager }
            verify(exactly = 0) { fixture.audioManager.isConnected }
            verify(exactly = 0) { fixture.audioManager.connectionStatus }
            verify(exactly = 0) { fixture.audioManager.openAudioConnection(any()) }
            verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
        }

    @Test
    fun `Given a connected owned session When the owned session guard runs Then return true`() = runTest {
        val fixture = voiceFixture()
        assertTrue(fixture.adapter.connect(fixture.channel), "the fixture must open an owned session")

        assertTrue(fixture.adapter.hasLiveOwnedSession, "a connected owned session must be live")
    }

    @Test
    fun `Given an owned session still connecting When the guard runs Then treat the connecting session as live`() =
        runTest {
            val fixture = voiceFixture()
            assertTrue(fixture.adapter.connect(fixture.channel), "the fixture must open an owned session")
            fixture.markConnectionStatus(ConnectionStatus.CONNECTING_AWAITING_ENDPOINT)

            assertTrue(
                fixture.adapter.hasLiveOwnedSession,
                "a connecting owned session must count as live, not as an external kick",
            )
        }

    @Test
    fun `Given JDA dropped the owned session When the guard runs Then report no live session`() = runTest {
        val fixture = voiceFixture()
        assertTrue(fixture.adapter.connect(fixture.channel), "the fixture must open an owned session")
        fixture.markDisconnected()

        assertFalse(
            fixture.adapter.hasLiveOwnedSession,
            "a genuine kick leaves the audio manager not connected or connecting",
        )
    }
}
