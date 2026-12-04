package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ExtendedAudioPlaylist
import com.github.topi314.lavasrc.ExtendedAudioPlaylist.Type.PLAYLIST
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FallbackSourceManagerTest {

    private val playerManager = mockk<AudioPlayerManager>()
    private val sourceName = mockk<AudioSourceManager>()
    private val info = AudioTrackInfo("Title", "Author", 1_000L, "https://youtube.com/watch?v=abc", false, "uri")
    private val track = mockk<InternalAudioTrack>()

    @Test
    fun `Given a primary track When loading Then it is wrapped with the fallback provider`() {
        every { sourceName.sourceName } returns "youtube"
        every { track.info } returns info
        every { sourceName.loadItem(any(), any()) } returns track
        val coordinator = FallbackSourceManager(listOf(sourceName, mockk()))

        val item = coordinator.loadItem(playerManager, AudioReference(info.identifier, null))

        assertTrue(item is FallbackAudioTrack)
        assertEquals(info, item.info)
        verify(exactly = 0) { track.process(any()) }
    }

    @Test
    fun `Given a throwing primary When loading Then the fallback provider is used`() {
        val fallback = mockk<AudioSourceManager>()
        every { sourceName.sourceName } returns "youtube"
        every { fallback.sourceName } returns "invidious"
        every { track.info } returns info
        every { sourceName.loadItem(any(), any()) } throws FriendlyException("blocked", FriendlyException.Severity.COMMON, null)
        every { fallback.loadItem(any(), any()) } returns track
        val coordinator = FallbackSourceManager(listOf(sourceName, fallback))

        val item = coordinator.loadItem(playerManager, AudioReference(info.identifier, null))

        // The last provider has nobody left to fall back to, so it needs no wrapper.
        assertTrue(item === track)
    }

    @Test
    fun `Given a NO_TRACK primary When loading Then the fallback provider is used`() {
        val fallback = mockk<AudioSourceManager>()
        every { sourceName.sourceName } returns "youtube"
        every { fallback.sourceName } returns "invidious"
        every { track.info } returns info
        every { sourceName.loadItem(any(), any()) } returns AudioReference.NO_TRACK
        every { fallback.loadItem(any(), any()) } returns track
        val coordinator = FallbackSourceManager(listOf(sourceName, fallback))

        val item = coordinator.loadItem(playerManager, AudioReference(info.identifier, null))

        // The last provider has nobody left to fall back to, so it needs no wrapper.
        assertTrue(item === track)
    }

    @Test
    fun `Given an extended playlist When loading Then its URL is preserved`() {
        val playlist = ExtendedAudioPlaylist(
            "List",
            listOf(track),
            PLAYLIST,
            "https://youtube.com/playlist?list=PL1",
            null,
            "Author",
            1,
        )
        every { sourceName.sourceName } returns "youtube"
        every { track.info } returns info
        every { sourceName.loadItem(any(), any()) } returns playlist
        val coordinator = FallbackSourceManager(listOf(sourceName, mockk()))

        val item = coordinator.loadItem(playerManager, AudioReference(info.identifier, null))

        assertTrue(item is ExtendedAudioPlaylist)
        assertEquals("https://youtube.com/playlist?list=PL1", item.url)
    }

    @Test
    fun `Given another provider later When loadFallback runs Then the result is wrapped too`() {
        val middle = mockk<AudioSourceManager>()
        val last = mockk<AudioSourceManager>()
        every { track.info } returns info
        every { sourceName.loadItem(any(), any()) } returns null
        every { middle.loadItem(any(), any()) } returns track
        val coordinator = FallbackSourceManager(listOf(sourceName, middle, last))
        coordinator.loadItem(playerManager, AudioReference(info.identifier, null))

        val result = coordinator.loadFallback(AudioReference(info.identifier, null), sourceName)

        assertTrue(result is FallbackAudioTrack)
    }

    @Test
    fun `Given no later provider When loadFallback runs Then null is returned`() {
        val coordinator = FallbackSourceManager(listOf(sourceName))

        assertNull(coordinator.loadFallback(AudioReference(info.identifier, null), sourceName))
    }
}
