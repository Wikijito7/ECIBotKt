package es.wokis.player.engine.source

import org.apache.http.HttpRequestInterceptor
import org.apache.http.client.methods.HttpRequestWrapper
import java.net.URI

/**
 * Adds the instance token to requests sent to the configured Invidious host only. Media streams
 * are loaded by lavaplayer's generic HTTP source, which knows nothing about Invidious, so this
 * interceptor is the bridge. It deliberately never adds the header to third-party hosts.
 */
internal fun invidiousTokenInterceptor(host: String, token: String): HttpRequestInterceptor =
    HttpRequestInterceptor { request, _ ->
        // HttpClient rewrites the request line to a relative path before running interceptors;
        // the wrapper still carries the original absolute URI.
        val uri = when (request) {
            is HttpRequestWrapper -> request.uri
            else -> runCatching { URI.create(request.requestLine.uri) }.getOrNull()
        }
        if (uri?.host?.equals(host, ignoreCase = true) == true &&
            !request.containsHeader(INVIDIOUS_TOKEN_HEADER)
        ) {
            request.addHeader(INVIDIOUS_TOKEN_HEADER, token)
        }
    }
