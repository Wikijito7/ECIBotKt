package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ytdlp.YtdlpAudioSourceManager
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.track.AudioItem
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * yt-dlp is the escape hatch for the failing YouTube clients, so a missing binary has to fail loudly
 * instead of letting the load fall through to the next provider. A silent handoff would swap a
 * visible deployment error for the very in-process clients yt-dlp exists to back up.
 *
 * `YtdlpAudioSourceManager.getProcess` wraps the `ProcessBuilder.start()` [IOException] into a
 * [RuntimeException], and `DefaultAudioPlayerManager.checkSourcesForItemOnce` does not catch it, so
 * the failure surfaces from `loadItemSync` before any later provider runs. These tests pin that
 * contract; they never start a real yt-dlp process or touch the network.
 */
class YtdlpFallbackContractTest {

    @Test
    fun `Given a missing yt-dlp binary When a search is loaded Then the process start failure surfaces`() {
        // Given
        val ytdlp = YtdlpAudioSourceManager(MISSING_BINARY)

        try {
            // When
            val failure = assertFailsWith<RuntimeException> {
                ytdlp.loadItem(mockk<AudioPlayerManager>(), AudioReference("ytsearch:jungla", null))
            }

            // Then
            val cause = assertIs<IOException>(failure.cause)
            assertTrue(cause.message.orEmpty().contains(MISSING_BINARY), cause.message.orEmpty())
        } finally {
            ytdlp.shutdown()
        }
    }

    @Test
    fun `Given a missing yt-dlp binary When the load runs Then it fails before any fallback provider is consulted`() {
        // Given
        val fallback: AudioSourceManager = mockk()
        every { fallback.loadItem(any(), any()) } returns mockk<AudioItem>()
        every { fallback.shutdown() } returns Unit
        val manager = DefaultAudioPlayerManager().apply {
            registerSourceManager(YtdlpAudioSourceManager(MISSING_BINARY))
            registerSourceManager(fallback)
        }

        try {
            // When
            val failure = assertFailsWith<RuntimeException> {
                manager.loadItemSync(AudioReference("ytsearch:jungla", null))
            }

            // Then
            assertIs<IOException>(failure.cause)
            verify(exactly = 0) { fallback.loadItem(any(), any()) }
        } finally {
            manager.shutdown()
        }
    }

    private companion object {
        // Absolute path: no PATH lookup can accidentally find a real binary and start a process.
        const val MISSING_BINARY = "/nonexistent/yt-dlp-binary-for-assert-ape"
    }
}
