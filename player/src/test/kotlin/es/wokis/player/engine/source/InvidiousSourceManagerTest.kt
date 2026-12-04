package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ExtendedAudioPlaylist
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import es.wokis.player.engine.NonRetryableTrackException
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.DataInput
import java.io.DataOutput
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvidiousSourceManagerTest {

    private val api = mockk<InvidiousApiClient> {
        justRun { configureRequests(any()) }
    }
    private val sourceManager = InvidiousSourceManager(api)
    private val playerManager = mockk<DefaultAudioPlayerManager>()

    @BeforeEach
    fun setUp() {
        every { api.baseUrl } returns "https://inv.example.org"
        every { api.token } returns "secret-token"
    }

    @Test
    fun `Given a manager When sourceName is called Then return invidious`() {
        assertEquals("invidious", sourceManager.sourceName)
    }

    @Test
    fun `Given a watch URL When loadItem runs Then return a track with the Invidious metadata`() {
        every { api.getVideo("abc") } returns InvidiousVideo(
            title = "Funny video",
            author = "Funny channel",
            lengthSeconds = "100",
            videoThumbnails = listOf(InvidiousThumbnail("https://inv.example.org/thumb.jpg")),
        )

        val item = sourceManager.loadItem(playerManager, AudioReference("https://youtu.be/abc", null))

        assertNotNull(item)
        assertTrue(item is InvidiousAudioTrack)
        assertEquals("Funny video", item.info.title)
        assertEquals("Funny channel", item.info.author)
        assertEquals(100_000L, item.info.length)
        assertEquals("https://www.youtube.com/watch?v=abc", item.info.identifier)
        assertEquals("https://www.youtube.com/watch?v=abc", item.info.uri)
        assertEquals("https://inv.example.org/thumb.jpg", item.info.artworkUrl)
        assertEquals("abc", item.videoId)
        assertFalse(item.info.isStream)
    }

    @Test
    fun `Given a search query When loadItem runs Then return a search playlist of Invidious tracks`() {
        every { api.search("lofi") } returns listOf(
            InvidiousSearchResult(type = "video", title = "Lofi", author = "Channel", videoId = "one", lengthSeconds = "10"),
            InvidiousSearchResult(type = "channel", title = "Ignored", videoId = "two"),
        )

        val item = sourceManager.loadItem(playerManager, AudioReference("ytsearch:lofi", null))

        assertNotNull(item)
        assertTrue(item is AudioPlaylist)
        assertTrue(item.isSearchResult)
        assertEquals("Invidious search: lofi", item.name)
        assertEquals(1, item.tracks.size)
        assertTrue(item.tracks.all { it is InvidiousAudioTrack })
        assertEquals("one", (item.tracks.first() as InvidiousAudioTrack).videoId)
    }

    @Test
    fun `Given a playlist URL When loadItem runs Then return its tracks`() {
        every { api.getPlaylist("PL123") } returns InvidiousPlaylist(
            title = "My list",
            videos = listOf(
                InvidiousSearchResult(type = "video", title = "Track", videoId = "vid", lengthSeconds = "20"),
            ),
        )

        val item = sourceManager.loadItem(
            playerManager,
            AudioReference("https://youtube.com/playlist?list=PL123", null),
        )

        assertNotNull(item)
        assertTrue(item is ExtendedAudioPlaylist)
        assertFalse(item.isSearchResult)
        assertEquals("My list", item.name)
        assertEquals("https://youtube.com/playlist?list=PL123", item.url)
        assertEquals(1, item.tracks.size)
        assertEquals("Track", item.tracks.first().info.title)
    }

    @Test
    fun `Given a channel URL When loadItem runs Then return its first-page videos as a playlist`() {
        every { api.resolveChannelId(any()) } returns "UC123"
        every { api.getChannelVideos("UC123") } returns InvidiousChannelVideos(
            videos = listOf(
                InvidiousSearchResult(type = "video", title = "Clip", author = "Channel", videoId = "clip-1"),
            ),
        )

        val item = sourceManager.loadItem(
            playerManager,
            AudioReference("https://www.youtube.com/channel/UC123", null),
        )

        assertNotNull(item)
        assertTrue(item is ExtendedAudioPlaylist)
        assertEquals("Invidious channel: Channel", item.name)
        assertEquals("https://www.youtube.com/channel/UC123", item.url)
        assertEquals(1, item.tracks.size)
        assertEquals("Clip", item.tracks.first().info.title)
        verify(exactly = 1) { api.getChannelVideos("UC123") }
    }

    @Test
    fun `Given an unrelated URL When loadItem runs Then return null`() {
        val item = sourceManager.loadItem(playerManager, AudioReference("https://soundcloud.com/a/b", null))

        assertNull(item)
    }

    @Test
    fun `Given a decoded Invidious track When decodeTrack runs Then recover its video id`() {
        val info = AudioTrackInfo(
            "Title",
            "Author",
            1_000L,
            "https://www.youtube.com/watch?v=abc",
            false,
            "https://www.youtube.com/watch?v=abc",
        )

        val track = sourceManager.decodeTrack(info, mockk<DataInput>())

        assertTrue(track is InvidiousAudioTrack)
        assertEquals(info, track.info)
        assertEquals("abc", track.videoId)
    }

    @Test
    fun `Given a track When encoding properties are inspected Then the identifier carries the state`() {
        val track = mockk<AudioTrack>()

        assertTrue(sourceManager.isTrackEncodable(track))
        sourceManager.encodeTrack(track, mockk<DataOutput>())
    }

    @Test
    fun `Given a failing HTTP delegate When loadDelegate runs Then the track is marked non-retryable`() {
        every { playerManager.loadItemSync(any<String>()) } throws FriendlyException(
            "That URL is not playable",
            FriendlyException.Severity.COMMON,
            null,
        )
        sourceManager.loadItem(playerManager, AudioReference("https://soundcloud.com/a/b", null))

        val failure = assertFailsWith<NonRetryableTrackException> {
            sourceManager.loadDelegate("https://inv.example.org/videoplayback?itag=140")
        }

        assertTrue(failure.message.orEmpty().contains("inv.example.org"))
        assertTrue(failure.message.orEmpty().contains("That URL is not playable"))
    }

    @Test
    fun `Given a manager When shutdown runs Then the API client is closed`() {
        justRun { api.close() }

        sourceManager.shutdown()

        verify(exactly = 1) { api.close() }
    }
}
