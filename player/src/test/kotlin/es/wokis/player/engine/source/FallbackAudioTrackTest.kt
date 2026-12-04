package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test

class FallbackAudioTrackTest {

    private val info = AudioTrackInfo("Title", "Author", 1_000L, "https://youtube.com/watch?v=abc", false, "uri")
    private val primary = mockk<InternalAudioTrack>()
    private val fallback = mockk<InternalAudioTrack>()
    private val coordinator = mockk<FallbackSourceManager>()
    private val failed = mockk<AudioSourceManager>()
    private val executor = mockk<LocalAudioTrackExecutor>()

    @Test
    fun `Given a working primary When process runs Then the fallback is not consulted`() {
        every { failed.sourceName } returns "youtube"
        justRun { primary.assignExecutor(any(), any()) }
        justRun { primary.process(any()) }
        justRun { fallback.assignExecutor(any(), any()) }
        justRun { fallback.process(any()) }

        FallbackAudioTrack(info, primary, coordinator, failed).process(executor)

        verify(exactly = 1) { primary.process(executor) }
        verify(exactly = 0) { coordinator.loadFallback(any(), any()) }
        verify(exactly = 0) { fallback.process(any()) }
    }

    @Test
    fun `Given a failing primary When process runs Then the fallback track plays`() {
        every { failed.sourceName } returns "youtube"
        justRun { primary.assignExecutor(any(), any()) }
        every { primary.process(any()) } throws FriendlyException("403", FriendlyException.Severity.COMMON, null)
        justRun { fallback.assignExecutor(any(), any()) }
        justRun { fallback.process(any()) }
        every { coordinator.loadFallback(any(), failed) } returns fallback

        FallbackAudioTrack(info, primary, coordinator, failed).process(executor)

        verify(exactly = 1) { coordinator.loadFallback(any(), failed) }
        verify(exactly = 1) { fallback.process(executor) }
    }
}
