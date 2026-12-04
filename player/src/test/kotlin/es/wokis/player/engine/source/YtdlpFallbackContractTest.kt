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
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * yt-dlp is the escape hatch for the failing YouTube clients, and the source chain has two layers.
 *
 * The raw [YtdlpAudioSourceManager] fails loudly: `getProcess` wraps the `ProcessBuilder.start()`
 * [IOException] into a [RuntimeException], and `DefaultAudioPlayerManager.checkSourcesForItemOnce`
 * does not catch it, so the failure surfaces from `loadItemSync` before any later provider runs.
 * That contract is pinned first and stays unchanged.
 *
 * [YtdlpFallbackAudioSourceManager] is the provider actually registered by [LavaAudioPlayerManagers]:
 * it catches the same [RuntimeException] and returns `null`, the chain's "try the next provider"
 * signal, so the v2 YouTube provider and its Tv OAuth client still receive the reference. These
 * tests never start a real yt-dlp process or touch the network.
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
    fun `Given a missing yt-dlp binary When the fallback wrapper loads a search Then it returns null`() {
        // Given
        val wrapper = missingBinaryWrapper()

        try {
            // When
            // The manager stays stub-free on purpose: the missing binary makes
            // `ProcessBuilder.start()` throw while yt-dlp is being spawned, i.e. before the
            // provider reads a single manager property. Asserting on a bare `mockk()` also keeps
            // the test honest — it cannot pass by accident through a stubbed manager.
            val item = wrapper.loadItem(mockk<AudioPlayerManager>(), AudioReference("ytsearch:jungla", null))

            // Then
            assertNull(item)
        } finally {
            wrapper.shutdown()
        }
    }

    @Test
    fun `Given a missing yt-dlp binary When the chain loads a search Then it falls through to the next provider`() {
        // Given
        val fallbackItem = mockk<AudioItem>()
        val fallback: AudioSourceManager = mockk()
        every { fallback.loadItem(any(), any()) } returns fallbackItem
        every { fallback.shutdown() } returns Unit
        val manager = DefaultAudioPlayerManager().apply {
            registerSourceManager(missingBinaryWrapper())
            registerSourceManager(fallback)
        }

        try {
            // When
            val item = manager.loadItemSync(AudioReference("ytsearch:jungla", null))

            // Then
            // A null from the wrapper is what lets the same `ytsearch:` reference reach the v2
            // provider instead of aborting the load.
            assertSame(fallbackItem, item)
            verify(exactly = 1) { fallback.loadItem(any(), any()) }
        } finally {
            manager.shutdown()
        }
    }

    private fun missingBinaryWrapper(): YtdlpAudioSourceManager = YtdlpFallbackAudioSourceManager(
        MISSING_BINARY,
        SEARCH_LIMIT,
        MIX_PLAYLIST_LOAD_LIMIT,
        PLAYLIST_LOAD_LIMIT,
        YTDLP_ARGS.copyOf(),
        YTDLP_ARGS.copyOf(),
    )

    private companion object {
        // Absolute path: no PATH lookup can accidentally find a real binary and start a process.
        const val MISSING_BINARY = "/nonexistent/yt-dlp-binary-for-assert-ape"
        const val SEARCH_LIMIT = 10
        const val MIX_PLAYLIST_LOAD_LIMIT = 25
        const val PLAYLIST_LOAD_LIMIT = 1000

        // Intentionally minimal: only what this contract needs to reach the process start. The
        // provider never parses the args here, so the production `--extractor-args` player_client
        // pin is not duplicated — it is asserted in PlayerSourceConfigurationTest.
        val YTDLP_ARGS = arrayOf("-q", "--no-warnings", "-f", "bestaudio", "-J")
    }
}
