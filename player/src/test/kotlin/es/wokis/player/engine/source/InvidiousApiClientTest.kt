package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterfaceManager
import es.wokis.player.engine.NonRetryableTrackException
import es.wokis.player.engine.RateLimitedException
import io.mockk.CapturingSlot
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.apache.http.HttpVersion
import org.apache.http.client.methods.CloseableHttpResponse
import org.apache.http.client.methods.HttpUriRequest
import org.apache.http.entity.ContentType
import org.apache.http.entity.StringEntity
import org.apache.http.message.BasicHeader
import org.apache.http.message.BasicStatusLine
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InvidiousApiClientTest {

    private val httpInterface = mockk<HttpInterface>()
    private val httpInterfaceManager = mockk<HttpInterfaceManager>()
    private val api = InvidiousApiClient(httpInterfaceManager).apply {
        baseUrl = "https://inv.example.org"
        token = "secret-token"
    }

    @BeforeEach
    fun setUp() {
        every { httpInterfaceManager.getInterface() } returns httpInterface
        justRun { httpInterface.close() }
    }

    @Test
    fun `Given a video id When getVideo runs Then the token header is sent and the JSON is decoded`() {
        val request = stubResponse(
            """
            {"title":"Video title","author":"Channel","lengthSeconds":95,
             "adaptiveFormats":[{"url":"/videoplayback?itag=140","itag":"140","type":"audio/mp4","bitrate":"128000"}]}
            """.trimIndent(),
        )

        val video = api.getVideo("abc-123")

        assertEquals("Video title", video.title)
        assertEquals("Channel", video.author)
        assertEquals(95_000L, video.lengthMillis)
        assertEquals("https://inv.example.org/api/v1/videos/abc-123?local=true", request.captured.uri.toString())
        assertEquals("secret-token", request.captured.getFirstHeader(INVIDIOUS_TOKEN_HEADER)?.value)
    }

    @Test
    fun `Given a scheme-less base URL When getVideo runs Then https is assumed`() {
        api.baseUrl = "invidious.nerdvpn.de"
        val request = stubResponse("""{"title":"Video"}""")

        api.getVideo("abc")

        assertEquals("https://invidious.nerdvpn.de/api/v1/videos/abc?local=true", request.captured.uri.toString())
    }

    @Test
    fun `Given a search query When search runs Then the encoded query is requested`() {
        val request = stubResponse("""[{"type":"video","title":"Result","videoId":"vid-1","lengthSeconds":10}]""")

        val results = api.search("lofi hip hop")

        assertEquals(listOf("vid-1"), results.map { it.videoId })
        assertEquals(
            "https://inv.example.org/api/v1/search?q=lofi+hip+hop&type=video",
            request.captured.uri.toString(),
        )
    }

    @Test
    fun `Given a playlist id When getPlaylist runs Then its videos are decoded`() {
        val request = stubResponse(
            """{"title":"List","videos":[{"type":"video","title":"One","videoId":"one"}]}""",
        )

        val playlist = api.getPlaylist("PL-123")

        assertEquals("List", playlist.title)
        assertEquals(listOf("one"), playlist.videos.map { it.videoId })
        assertEquals("https://inv.example.org/api/v1/playlists/PL-123", request.captured.uri.toString())
    }

    @Test
    fun `Given a playable video When resolveAudioUrl runs Then the best audio URL is resolved`() {
        api.useProxy = false
        stubResponse(
            """
            {"title":"Video","adaptiveFormats":[
              {"url":"/videoplayback?itag=140","itag":"140","type":"audio/mp4","bitrate":"128000"},
              {"url":"https://r5.googlevideo.com/videoplayback","itag":"251","type":"audio/webm","bitrate":"192000"}
            ]}
            """.trimIndent(),
        )

        assertEquals("https://r5.googlevideo.com/videoplayback", api.resolveAudioUrl("abc"))
    }

    @Test
    fun `Given a channel id When getChannelVideos runs Then the first page is requested once`() {
        val request = stubResponse(
            """{"videos":[{"type":"video","title":"Clip","videoId":"vid-1"}],"continuation":"next-page"}""",
        )

        val videos = api.getChannelVideos("UC-123")

        assertEquals(listOf("vid-1"), videos.videos.map { it.videoId })
        assertEquals("https://inv.example.org/api/v1/channels/UC-123/videos", request.captured.uri.toString())
    }

    @Test
    fun `Given proxying disabled When getVideo runs Then no local parameter is sent`() {
        api.useProxy = false
        val request = stubResponse("""{"title":"No proxy"}""")

        api.getVideo("abc")

        assertEquals("https://inv.example.org/api/v1/videos/abc", request.captured.uri.toString())
    }

    @Test
    fun `Given an instance that ignores local When resolveAudioUrl runs Then direct Google URLs are proxied`() {
        stubResponse(
            """
            {"adaptiveFormats":[
              {"url":"https://rr3---sn.googlevideo.com/videoplayback?id=abc&itag=140","itag":"140",
               "type":"audio/mp4","bitrate":"128000"}
            ]}
            """.trimIndent(),
        )

        val url = api.resolveAudioUrl("abc")

        assertEquals(
            "https://inv.example.org/videoplayback?id=abc&itag=140&host=rr3---sn.googlevideo.com",
            url,
        )
    }

    @Test
    fun `Given a canonical channel id When resolveChannelId runs Then no lookup is needed`() {
        val channel = InvidiousTarget.Channel(
            "UC1234567890123456789012",
            "https://youtube.com/channel/UC1234567890123456789012",
        )

        val resolved = api.resolveChannelId(channel)

        assertEquals("UC1234567890123456789012", resolved)
        verify(exactly = 0) { httpInterface.execute(any<HttpUriRequest>()) }
    }

    @Test
    fun `Given a handle When resolveChannelId runs Then the ucid from resolveurl is used`() {
        val request = stubResponse("""{"ucid":"UC1234567890123456789012"}""")
        val channel = InvidiousTarget.Channel("@MrBeast", "https://www.youtube.com/@MrBeast")

        val resolved = api.resolveChannelId(channel)

        assertEquals("UC1234567890123456789012", resolved)
        assertEquals(
            "https://inv.example.org/api/v1/resolveurl?url=https%3A%2F%2Fwww.youtube.com%2F%40MrBeast",
            request.captured.uri.toString(),
        )
    }

    @Test
    fun `Given a 403 When getVideo runs Then a non-retryable failure is raised`() {
        stubResponse("{}", statusCode = 403)

        assertFailsWith<NonRetryableTrackException> { api.getVideo("abc") }
    }

    @Test
    fun `Given a 429 When getVideo runs Then a retryable failure is raised`() {
        stubResponse("{}", statusCode = 429)

        val failure = assertFailsWith<FriendlyException> { api.getVideo("abc") }

        assertTrue(failure !is NonRetryableTrackException)
    }

    @Test
    fun `Given no audio formats When resolveAudioUrl runs Then a non-retryable failure is raised`() {
        stubResponse("""{"title":"Unavailable","error":"Video unavailable"}""")

        assertFailsWith<NonRetryableTrackException> { api.resolveAudioUrl("abc") }
    }

    @Test
    fun `Given an error status When getVideo runs Then a FriendlyException is raised`() {
        stubResponse("{}", statusCode = 403)

        val failure = assertFailsWith<FriendlyException> { api.getVideo("abc") }

        assertTrue(failure.message.orEmpty().contains("403"))
    }

    @Test
    fun `Given a 429 with delta-seconds When getVideo runs Then retry-after is honoured`() {
        stubResponse("{}", statusCode = 429, headers = mapOf("Retry-After" to "5"))

        val failure = assertFailsWith<RateLimitedException> { api.getVideo("abc") }

        assertEquals(5_000L, failure.retryAfterMillis)
    }

    @Test
    fun `Given a 429 with an HTTP date When getVideo runs Then retry-after is honoured`() {
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            Instant.now().plusSeconds(7).atZone(ZoneOffset.UTC),
        )
        stubResponse("{}", statusCode = 429, headers = mapOf("Retry-After" to date))

        val failure = assertFailsWith<RateLimitedException> { api.getVideo("abc") }

        assertTrue(failure.retryAfterMillis in 5_000L..8_000L)
    }

    @Test
    fun `Given a 429 without a header When getVideo runs Then a default delay is used`() {
        stubResponse("{}", statusCode = 429)

        val failure = assertFailsWith<RateLimitedException> { api.getVideo("abc") }

        assertEquals(1_000L, failure.retryAfterMillis)
    }

    @Test
    fun `Given a huge retry-after When getVideo runs Then the delay is capped`() {
        stubResponse("{}", statusCode = 429, headers = mapOf("Retry-After" to "120"))

        val failure = assertFailsWith<RateLimitedException> { api.getVideo("abc") }

        assertEquals(60_000L, failure.retryAfterMillis)
    }

    @Test
    fun `Given no token When getVideo runs Then no token header is sent`() {
        api.token = ""
        val request = stubResponse("""{"title":"No token"}""")

        api.getVideo("abc")

        assertEquals(null, request.captured.getFirstHeader(INVIDIOUS_TOKEN_HEADER))
    }

    private fun stubResponse(
        body: String,
        statusCode: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ): CapturingSlot<HttpUriRequest> {
        val request = slot<HttpUriRequest>()
        val response = mockk<CloseableHttpResponse> {
            every { statusLine } returns BasicStatusLine(HttpVersion.HTTP_1_1, statusCode, "status")
            every { entity } returns StringEntity(body, ContentType.APPLICATION_JSON)
            every { getFirstHeader(any<String>()) } returns null
            headers.forEach { (name, value) -> every { getFirstHeader(name) } returns BasicHeader(name, value) }
            justRun { close() }
        }
        every { httpInterface.execute(capture(request)) } returns response
        return request
    }
}
