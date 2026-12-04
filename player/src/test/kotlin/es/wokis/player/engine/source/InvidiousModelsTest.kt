package es.wokis.player.engine.source

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvidiousModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun `Given adaptive audio formats When selecting a stream Then prefer the highest bitrate audio-only format`() {
        val video = InvidiousVideo(
            adaptiveFormats = listOf(
                InvidiousFormat(url = "/videoplayback?itag=140", itag = "140", type = "audio/mp4", bitrate = "128000"),
                InvidiousFormat(url = "/videoplayback?itag=251", itag = "251", type = "audio/webm", bitrate = "192000"),
                InvidiousFormat(url = "/videoplayback?itag=133", itag = "133", type = "video/mp4", bitrate = "999999"),
            ),
            formatStreams = listOf(InvidiousFormat(url = "/videoplayback?itag=18", itag = "18", bitrate = "500000")),
        )

        assertEquals("https://inv.example.org/videoplayback?itag=251", video.selectAudioUrl("https://inv.example.org"))
    }

    @Test
    fun `Given no audio-only formats When selecting a stream Then fall back to a progressive stream`() {
        val video = InvidiousVideo(
            formatStreams = listOf(
                InvidiousFormat(url = "/videoplayback?itag=18", itag = "18", bitrate = "300000"),
                InvidiousFormat(url = "/videoplayback?itag=22", itag = "22", bitrate = "500000"),
            ),
        )

        assertEquals("https://inv.example.org/videoplayback?itag=22", video.selectAudioUrl("https://inv.example.org/"))
    }

    @Test
    fun `Given an absolute stream URL When selecting a stream Then keep it unchanged`() {
        val url = "https://r5.googlevideo.com/videoplayback?expire=1"
        val video = InvidiousVideo(
            adaptiveFormats = listOf(InvidiousFormat(url = url, itag = "140", type = "audio/mp4", bitrate = "128000")),
        )

        assertEquals(url, video.selectAudioUrl("https://inv.example.org"))
    }

    @Test
    fun `Given no formats When selecting a stream Then return null`() {
        assertNull(InvidiousVideo().selectAudioUrl("https://inv.example.org"))
    }

    @Test
    fun `Given a bare host When normalized Then https is assumed`() {
        assertEquals("https://invidious.nerdvpn.de", "invidious.nerdvpn.de".normalizeInvidiousBaseUrl())
        assertEquals("https://inv.example.org", "https://inv.example.org/".normalizeInvidiousBaseUrl())
        assertEquals("http://localhost:3000", "http://localhost:3000".normalizeInvidiousBaseUrl())
        assertEquals("invidious.nerdvpn.de", "invidious.nerdvpn.de".invidiousHost())
        assertEquals(
            "https://invidious.nerdvpn.de/videoplayback?itag=140",
            "/videoplayback?itag=140".resolveAgainst("invidious.nerdvpn.de"),
        )
    }

    @Test
    fun `Given direct Google media URLs When proxying Then rewrite them to the instance endpoint`() {
        val direct = "https://rr3---sn.googlevideo.com/videoplayback?id=abc&itag=140"

        assertEquals(
            "https://inv.example.org/videoplayback?id=abc&itag=140&host=rr3---sn.googlevideo.com",
            direct.toInvidiousProxyUrl("inv.example.org", enabled = true),
        )
        assertEquals(direct, direct.toInvidiousProxyUrl("inv.example.org", enabled = false))
        assertEquals(
            "https://inv.example.org/videoplayback?id=abc",
            "https://inv.example.org/videoplayback?id=abc".toInvidiousProxyUrl("inv.example.org", true),
        )
        assertEquals(
            "https://inv.example.org/videoplayback?id=abc&host=already-set",
            "https://rr3---sn.googlevideo.com/videoplayback?id=abc&host=already-set"
                .toInvidiousProxyUrl("inv.example.org", true),
        )
        assertEquals(
            "https://inv.example.org/proxy/videoplayback?id=140",
            "/videoplayback?id=140".resolveAgainst("https://inv.example.org/proxy"),
        )
    }

    @Test
    fun `Given numeric API fields When decoded Then parse ids bitrates and durations`() {
        val payload = """
            {
              "title": "A video",
              "author": "A channel",
              "lengthSeconds": 212,
              "videoThumbnails": [{"url": "https://inv.example.org/thumb.jpg", "quality": "medium"}],
              "adaptiveFormats": [
                {"url": "/videoplayback?itag=140", "itag": 140, "type": "audio/mp4", "bitrate": 128000}
              ],
              "unknownInstanceField": "ignored"
            }
        """.trimIndent()

        val video = json.decodeFromString<InvidiousVideo>(payload)

        assertEquals(212_000L, video.lengthMillis)
        assertEquals("https://inv.example.org/thumb.jpg", video.artworkUrl)
        assertEquals("https://inv.example.org/videoplayback?itag=140", video.selectAudioUrl("https://inv.example.org"))
    }

    @Test
    fun `Given search results When decoded Then filter video entries by type`() {
        val payload = """
            [
              {"type": "video", "title": "First", "author": "Channel", "videoId": "abc", "lengthSeconds": 42},
              {"type": "channel", "title": "Not a video", "videoId": "xyz"}
            ]
        """.trimIndent()

        val results = json.decodeFromString<List<InvidiousSearchResult>>(payload)

        assertEquals(2, results.size)
        assertTrue(results.first().isVideo)
        assertEquals(42_000L, results.first().lengthMillis)
        assertEquals("Not a video", results[1].displayTitle())
        assertEquals("Invidious", results[1].displayAuthor())
    }

    @Test
    fun `Given a playlist When decoded Then expose its videos`() {
        val payload = """
            {"title": "My playlist", "author": "Someone", "videos": [
              {"type": "video", "title": "One", "videoId": "one", "lengthSeconds": 10}
            ]}
        """.trimIndent()

        val playlist = json.decodeFromString<InvidiousPlaylist>(payload)

        assertEquals("My playlist", playlist.title)
        assertEquals(listOf("one"), playlist.videos.map { it.videoId })
    }
}
