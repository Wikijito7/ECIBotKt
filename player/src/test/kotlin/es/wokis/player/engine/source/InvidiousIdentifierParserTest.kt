package es.wokis.player.engine.source

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvidiousIdentifierParserTest {

    @Test
    fun `Given a standard watch URL When parsed Then return its video id and canonical URI`() {
        val target = InvidiousIdentifierParser.parse("https://www.youtube.com/watch?v=abc123XYZ_9")

        assertTrue(target is InvidiousTarget.Video)
        assertEquals("abc123XYZ_9", target.videoId)
        assertEquals("https://www.youtube.com/watch?v=abc123XYZ_9", target.canonicalUri)
    }

    @Test
    fun `Given short and embedded YouTube URLs When parsed Then return the video id`() {
        val inputs = listOf(
            "https://youtu.be/abc123XYZ_9",
            "https://youtube.com/embed/abc123XYZ_9",
            "https://m.youtube.com/shorts/abc123XYZ_9",
            "https://music.youtube.com/live/abc123XYZ_9?feature=share",
        )

        inputs.forEach { input ->
            val target = InvidiousIdentifierParser.parse(input)
            assertTrue(target is InvidiousTarget.Video, "Expected a video for $input")
            assertEquals("abc123XYZ_9", target.videoId, "Wrong id for $input")
        }
    }

    @Test
    fun `Given encoded query parameters When parsed Then decode the video id`() {
        val target = InvidiousIdentifierParser.parse("https://youtube.com/watch?list=PL1&v=abc%2B123")

        assertTrue(target is InvidiousTarget.Video)
        assertEquals("abc+123", target.videoId)
    }

    @Test
    fun `Given a playlist URL When parsed Then return the playlist id`() {
        val target = InvidiousIdentifierParser.parse("https://www.youtube.com/playlist?list=PL12345")

        assertTrue(target is InvidiousTarget.Playlist)
        assertEquals("PL12345", target.playlistId)
        assertEquals("https://www.youtube.com/playlist?list=PL12345", target.sourceUrl)
    }

    @Test
    fun `Given a watch URL with a list When parsed Then prefer the video`() {
        val target = InvidiousIdentifierParser.parse("https://youtube.com/watch?v=abc123&list=PL12345")

        assertTrue(target is InvidiousTarget.Video)
        assertEquals("abc123", target.videoId)
    }

    @Test
    fun `Given channel URLs When parsed Then return the channel id`() {
        val cases = listOf(
            "https://www.youtube.com/channel/UCM9KEEuzacwVlkt9JfJad7g" to "UCM9KEEuzacwVlkt9JfJad7g",
            "https://youtube.com/c/some-channel" to "some-channel",
            "https://youtube.com/user/some-user" to "some-user",
            "https://youtube.com/@some-handle/videos" to "@some-handle",
            "https://inv.example.org/channel/UCM9KEEuzacwVlkt9JfJad7g" to "UCM9KEEuzacwVlkt9JfJad7g",
        )

        cases.forEach { (input, expectedId) ->
            val target = InvidiousIdentifierParser.parse(input, "inv.example.org")
            assertTrue(target is InvidiousTarget.Channel, "Expected a channel for $input")
            assertEquals(expectedId, target.channelId)
            assertEquals(input, target.sourceUrl)
        }
    }

    @Test
    fun `Given YouTube search prefixes When parsed Then return trimmed queries`() {
        val ytSearch = InvidiousIdentifierParser.parse("ytsearch:  \"lofi hip hop\"  ")
        val ivSearch = InvidiousIdentifierParser.parse("IVSEARCH:some query")

        assertEquals(InvidiousTarget.Search("lofi hip hop"), ytSearch)
        assertEquals(InvidiousTarget.Search("some query"), ivSearch)
    }

    @Test
    fun `Given an invidious scheme When parsed Then return the video id`() {
        val target = InvidiousIdentifierParser.parse("invidious://abc123?t=10")

        assertEquals(InvidiousTarget.Video("abc123", "https://www.youtube.com/watch?v=abc123"), target)
    }

    @Test
    fun `Given an Invidious host When parsed Then claim its watch and playlist pages`() {
        val host = "inv.example.org"
        val watch = InvidiousIdentifierParser.parse("https://$host/watch?v=abc123", host)
        val playlist = InvidiousIdentifierParser.parse("https://$host/playlist?list=PL12345", host)

        assertTrue(watch is InvidiousTarget.Video)
        assertEquals("abc123", watch.videoId)
        assertEquals(
            InvidiousTarget.Playlist("PL12345", "https://$host/playlist?list=PL12345"),
            playlist,
        )
    }

    @Test
    fun `Given a media URL on the Invidious host When parsed Then return null`() {
        val target = InvidiousIdentifierParser.parse(
            "https://inv.example.org/videoplayback?itag=140",
            "inv.example.org",
        )

        assertNull(target)
    }

    @Test
    fun `Given differently cased hosts When parsed Then the URL is still claimed`() {
        val youtube = InvidiousIdentifierParser.parse("https://WWW.YOUTUBE.COM/watch?v=abc123")
        val invidious = InvidiousIdentifierParser.parse(
            "https://INV.EXAMPLE.ORG/watch?v=abc123",
            "inv.example.org",
        )

        assertTrue(youtube is InvidiousTarget.Video)
        assertEquals("abc123", youtube.videoId)
        assertTrue(invidious is InvidiousTarget.Video)
        assertEquals("abc123", invidious.videoId)
    }

    @Test
    fun `Given unrelated URLs or empty queries When parsed Then return null`() {
        val inputs = listOf(
            "https://soundcloud.com/some/track",
            "https://inv.example.org/watch?v=abc123",
            "ftp://youtube.com/watch?v=abc123",
            "ytsearch:   ",
            "https://www.youtube.com/playlist",
            "https://www.youtube.com/watch?list=PL1",
        )

        inputs.forEach { assertNull(InvidiousIdentifierParser.parse(it), "Expected null for $it") }
    }
}
