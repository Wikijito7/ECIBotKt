package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InvidiousAudioTrackTest {

    private val sourceManager = mockk<InvidiousSourceManager>()
    private val trackInfo = AudioTrackInfo(
        "Title",
        "Channel",
        42_000L,
        "https://www.youtube.com/watch?v=abc",
        false,
        "https://www.youtube.com/watch?v=abc",
    )

    @Test
    fun `Given no explicit video id When a track is created Then the id is read from the identifier`() {
        val track = InvidiousAudioTrack(trackInfo, sourceManager)

        assertEquals("abc", track.videoId)
        assertEquals(sourceManager, track.sourceManager)
    }

    @Test
    fun `Given a track When shallow cloned Then its video id and source manager are preserved`() {
        val track = InvidiousAudioTrack(trackInfo, sourceManager, "other-id")

        val clone = track.makeClone()

        assertTrue(clone is InvidiousAudioTrack)
        assertEquals("other-id", clone.videoId)
        assertEquals(trackInfo, clone.info)
        assertEquals(sourceManager, clone.sourceManager)
        assertTrue(clone !== track)
    }

    @Test
    fun `Given a playable track When process runs Then the resolved stream is delegated to lavaplayer`() {
        val streamUrl = "https://inv.example.org/videoplayback?itag=140"
        val delegate = mockk<InternalAudioTrack>()
        val executor = mockk<LocalAudioTrackExecutor>()
        justRun { delegate.assignExecutor(any(), any()) }
        justRun { delegate.process(any()) }
        every { sourceManager.resolveAudioUrl("abc") } returns streamUrl
        every { sourceManager.loadDelegate(streamUrl) } returns delegate

        InvidiousAudioTrack(trackInfo, sourceManager, "abc").process(executor)

        verify(exactly = 1) { sourceManager.resolveAudioUrl("abc") }
        verify(exactly = 1) { sourceManager.loadDelegate(streamUrl) }
        verify(exactly = 1) { delegate.assignExecutor(executor, false) }
        verify(exactly = 1) { delegate.process(executor) }
    }
}
