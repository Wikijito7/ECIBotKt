package es.wokis.player.engine.source

import org.apache.http.client.methods.HttpGet
import org.apache.http.client.methods.HttpRequestWrapper
import org.apache.http.protocol.BasicHttpContext
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InvidiousTokenInterceptorTest {

    private val interceptor = invidiousTokenInterceptor("inv.example.org", "secret-token")
    private val context = BasicHttpContext()

    @Test
    fun `Given an Invidious media request When processed Then the token header is added`() {
        val request = HttpRequestWrapper.wrap(HttpGet("https://inv.example.org/videoplayback?itag=140"))

        interceptor.process(request, context)

        assertEquals("secret-token", request.getFirstHeader(INVIDIOUS_TOKEN_HEADER)?.value)
    }

    @Test
    fun `Given a third-party host When processed Then no token is leaked`() {
        val request = HttpRequestWrapper.wrap(HttpGet("https://r5.googlevideo.com/videoplayback?itag=140"))

        interceptor.process(request, context)

        assertNull(request.getFirstHeader(INVIDIOUS_TOKEN_HEADER))
    }

    @Test
    fun `Given a plain request with an absolute URI When processed Then the token is added`() {
        val request = HttpGet("https://inv.example.org/watch?v=abc")

        interceptor.process(request, context)

        assertEquals("secret-token", request.getFirstHeader(INVIDIOUS_TOKEN_HEADER)?.value)
    }

    @Test
    fun `Given a request that already has the token When processed twice Then it is not duplicated`() {
        val request = HttpRequestWrapper.wrap(HttpGet("https://inv.example.org/videoplayback"))

        interceptor.process(request, context)
        interceptor.process(request, context)

        assertEquals(1, request.getHeaders(INVIDIOUS_TOKEN_HEADER).size)
    }
}
