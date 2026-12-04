package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException.Severity.COMMON
import com.sedmelluq.discord.lavaplayer.tools.io.HttpClientTools
import com.sedmelluq.discord.lavaplayer.tools.io.HttpConfigurable
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterfaceManager
import es.wokis.player.engine.NonRetryableTrackException
import es.wokis.player.engine.RateLimitedException
import kotlinx.serialization.json.Json
import org.apache.http.HttpResponse
import org.apache.http.client.config.RequestConfig
import org.apache.http.client.methods.CloseableHttpResponse
import org.apache.http.client.methods.HttpGet
import org.apache.http.impl.client.HttpClientBuilder
import org.apache.http.util.EntityUtils
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.function.Consumer
import java.util.function.Function
import kotlin.text.Charsets.UTF_8

internal const val INVIDIOUS_TOKEN_HEADER = "X-Invidious-Token"

private const val RETRY_AFTER_HEADER = "Retry-After"

private val LOG = LoggerFactory.getLogger(InvidiousApiClient::class.java)

private const val VIDEOS_ENDPOINT = "/api/v1/videos/"
private const val SEARCH_ENDPOINT = "/api/v1/search"
private const val PLAYLISTS_ENDPOINT = "/api/v1/playlists/"
private const val CHANNELS_ENDPOINT = "/api/v1/channels/"
private const val RESOLVE_URL_ENDPOINT = "/api/v1/resolveurl"
private const val FIRST_CLIENT_ERROR = 400
private const val LAST_CLIENT_ERROR = 499
private const val TOO_MANY_REQUESTS = 429
private const val CHANNEL_ID_SUFFIX_LENGTH = 22
private const val DEFAULT_RETRY_AFTER_MILLIS = 1_000L
private const val MAX_RETRY_AFTER_MILLIS = 60_000L
private const val MIN_SUCCESS_STATUS = 200
private const val MAX_SUCCESS_STATUS = 299
private val SUCCESS_STATUS_RANGE = MIN_SUCCESS_STATUS..MAX_SUCCESS_STATUS
private val CHANNEL_ID_PATTERN = Regex("^UC[\\w-]{$CHANNEL_ID_SUFFIX_LENGTH}$")

/** Small HTTP + JSON client for the configured Invidious instance. */
internal class InvidiousApiClient(
    private val httpInterfaceManager: HttpInterfaceManager = HttpClientTools.createDefaultThreadLocalManager(),
) : HttpConfigurable, AutoCloseable {

    @Volatile
    var baseUrl: String = ""

    @Volatile
    var token: String = ""

    @Volatile
    var useProxy: Boolean = true

    fun getVideo(videoId: String): InvidiousVideo =
        getJson("$VIDEOS_ENDPOINT${encode(videoId)}${if (useProxy) "?local=true" else ""}")

    fun search(query: String): List<InvidiousSearchResult> =
        getJson<List<InvidiousSearchResult>>("$SEARCH_ENDPOINT?q=${encode(query)}&type=video")

    fun getPlaylist(playlistId: String): InvidiousPlaylist =
        getJson("$PLAYLISTS_ENDPOINT${encode(playlistId)}")

    fun getChannelVideos(channelId: String): InvidiousChannelVideos =
        getJson("$CHANNELS_ENDPOINT${encode(channelId)}/videos")

    /** Handles and legacy `/c/`, `/user/` links are not accepted by the channel videos endpoint. */
    fun resolveChannelId(target: InvidiousTarget.Channel): String {
        if (CHANNEL_ID_PATTERN.matches(target.channelId)) return target.channelId
        val resolved = getJson<InvidiousResolvedUrl>(
            "$RESOLVE_URL_ENDPOINT?url=${encode(target.sourceUrl)}",
        )
        return resolved.ucid.takeIf { it.isNotBlank() }
            ?: throw FriendlyException(
                "Invidious could not resolve channel '${target.channelId}'",
                COMMON,
                null,
            )
    }

    fun resolveAudioUrl(videoId: String): String {
        val video = getVideo(videoId)
        val streamUrl = video.selectAudioUrl(baseUrl)
        if (streamUrl == null) {
            LOG.warn(
                "Invidious has no audio format for {} (instance error: '{}', adaptive={}, progressive={})",
                videoId,
                video.error.ifBlank { "none" },
                video.adaptiveFormats.size,
                video.formatStreams.size,
            )
            throw NonRetryableTrackException("Invidious returned no playable audio format")
        }
        val proxied = streamUrl.toInvidiousProxyUrl(baseUrl, useProxy)
        val host = runCatching { URI.create(proxied).host }.getOrNull() ?: "unknown"
        LOG.debug("Invidious stream for {} resolved to host {}", videoId, host)
        return proxied
    }

    private inline fun <reified T> getJson(pathWithQuery: String): T {
        check(baseUrl.isNotBlank()) { "Invidious base URL is not configured" }

        val uri = URI.create(baseUrl.normalizeInvidiousBaseUrl() + pathWithQuery)
        val request = HttpGet(uri).apply {
            if (token.isNotBlank()) addHeader(INVIDIOUS_TOKEN_HEADER, token)
        }

        httpInterfaceManager.getInterface().use { httpInterface ->
            httpInterface.execute(request).use { response ->
                return decodeResponse(response)
            }
        }
    }

    private inline fun <reified T> decodeResponse(response: CloseableHttpResponse): T {
        val status = response.statusLine.statusCode
        if (status == TOO_MANY_REQUESTS) throw RateLimitedException(retryAfterMillis(response))
        if (status !in SUCCESS_STATUS_RANGE) throw statusFailure(status)
        val body = response.entity?.let { EntityUtils.toString(it, UTF_8) }.orEmpty()
        return json.decodeFromString(body)
    }

    private fun statusFailure(status: Int): FriendlyException {
        val message = "Invidious request failed with HTTP $status"
        return if (status in FIRST_CLIENT_ERROR..LAST_CLIENT_ERROR) {
            NonRetryableTrackException(message)
        } else {
            FriendlyException(message, COMMON, null)
        }
    }

    private fun retryAfterMillis(response: HttpResponse): Long {
        val header = response.getFirstHeader(RETRY_AFTER_HEADER)?.value?.trim().orEmpty()
        val millis = header.toLongOrNull()?.let { it * 1_000L }
            ?: runCatching {
                val date = DateTimeFormatter.RFC_1123_DATE_TIME.parse(header, Instant::from)
                Duration.between(Instant.now(), date).toMillis().coerceAtLeast(0L)
            }.getOrDefault(DEFAULT_RETRY_AFTER_MILLIS)
        return millis.coerceIn(DEFAULT_RETRY_AFTER_MILLIS, MAX_RETRY_AFTER_MILLIS)
    }

    override fun configureRequests(configurator: Function<RequestConfig, RequestConfig>) =
        httpInterfaceManager.configureRequests(configurator)

    override fun configureBuilder(configurator: Consumer<HttpClientBuilder>) =
        httpInterfaceManager.configureBuilder(configurator)

    fun getHttpInterface() = httpInterfaceManager.getInterface()

    override fun close() = httpInterfaceManager.close()

    private fun encode(value: String): String = URLEncoder.encode(value, UTF_8)

    private companion object {
        val json: Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
