package es.wokis.jda.player

import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

private val LOG = LoggerFactory.getLogger("es.wokis.jda.player.KokoroStartupProbe")

private const val PROBE_TIMEOUT_MILLIS = 2_000
private const val HTTP_PORT = 80
private const val HTTPS_PORT = 443

/**
 * Best-effort boot check for the configured Kokoro TTS endpoint.
 *
 * A TCP connect catches a wrong host, a wrong port or a service that is not up. The HTTP status is
 * deliberately ignored because the API does not have to serve its root path. Failures are logged
 * with the exception class only; no [Exception] aborts the boot (the handler catches [Exception]).
 */
internal fun probeKokoroStartup(baseUrl: String) {
    if (baseUrl.isBlank()) return
    try {
        connect(URI.create(baseUrl))
    } catch (error: Exception) {
        LOG.warn("Kokoro TTS endpoint is unreachable at startup ({})", error.javaClass.simpleName)
    }
}

private fun connect(uri: URI) {
    val scheme = uri.scheme?.lowercase() ?: error("Kokoro base URL has no scheme")
    val port = when {
        uri.port > 0 -> uri.port
        scheme == "https" -> HTTPS_PORT
        scheme == "http" -> HTTP_PORT
        else -> error("Kokoro base URL has an unsupported scheme")
    }
    val host = uri.host ?: error("Kokoro base URL has no host")
    Socket().use { socket -> socket.connect(InetSocketAddress(host, port), PROBE_TIMEOUT_MILLIS) }
}
