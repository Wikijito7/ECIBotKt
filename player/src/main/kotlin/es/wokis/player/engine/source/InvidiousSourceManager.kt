package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ExtendedAudioPlaylist
import com.github.topi314.lavasrc.ExtendedAudioPlaylist.Type.PLAYLIST
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.io.HttpConfigurable
import com.sedmelluq.discord.lavaplayer.track.AudioItem
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.BasicAudioPlaylist
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack
import es.wokis.player.engine.NonRetryableTrackException
import org.apache.http.client.config.RequestConfig
import org.apache.http.impl.client.HttpClientBuilder
import org.slf4j.LoggerFactory
import java.io.DataInput
import java.io.DataOutput
import java.net.URI
import java.util.function.Consumer
import java.util.function.Function

private const val CONNECT_TIMEOUT_MILLIS = 30_000
private const val SOCKET_TIMEOUT_MILLIS = 30_000
private const val CONNECTION_REQUEST_TIMEOUT_MILLIS = 30_000
private const val SEARCH_PLAYLIST_PREFIX = "Invidious search: "
private const val DEFAULT_PLAYLIST_TITLE = "Invidious playlist"
private const val CHANNEL_PLAYLIST_PREFIX = "Invidious channel: "
private const val SOURCE_NAME = "invidious"

private val LOG = LoggerFactory.getLogger(InvidiousSourceManager::class.java)

/**
 * YouTube playback through an Invidious instance. When enabled it is registered before the
 * direct YouTube provider, so watch URLs, `ytsearch:` queries and playlists are resolved through
 * the Invidious API instead of asking YouTube from a blocked IP.
 */
internal class InvidiousSourceManager(
    internal val api: InvidiousApiClient = InvidiousApiClient(),
) : AudioSourceManager, HttpConfigurable {

    /** Captured from [loadItem]; used later to delegate stream playback to the HTTP source. */
    @Volatile
    private var playerManager: AudioPlayerManager? = null

    var baseUrl: String
        get() = api.baseUrl
        set(value) {
            api.baseUrl = value
        }

    var token: String
        get() = api.token
        set(value) {
            api.token = value
        }

    var useInvidiousProxy: Boolean
        get() = api.useProxy
        set(value) {
            api.useProxy = value
        }

    init {
        configureRequests { config ->
            RequestConfig.copy(config)
                .setConnectTimeout(CONNECT_TIMEOUT_MILLIS)
                .setSocketTimeout(SOCKET_TIMEOUT_MILLIS)
                .setConnectionRequestTimeout(CONNECTION_REQUEST_TIMEOUT_MILLIS)
                .build()
        }
    }

    override fun getSourceName(): String = SOURCE_NAME

    override fun loadItem(manager: AudioPlayerManager, reference: AudioReference): AudioItem? {
        playerManager = manager
        val target = InvidiousIdentifierParser.parse(reference.identifier, invidiousHost()) ?: return null
        return when (target) {
            is InvidiousTarget.Video -> loadVideo(target)
            is InvidiousTarget.Search -> loadSearch(target.query)
            is InvidiousTarget.Playlist -> loadPlaylist(target)
            is InvidiousTarget.Channel -> loadChannel(target)
        }
    }

    internal fun resolveAudioUrl(videoId: String): String = api.resolveAudioUrl(videoId)

    /** Hands the resolved stream URL to lavaplayer's probing HTTP source (mp4, opus, mp3, ...). */
    internal fun loadDelegate(streamUrl: String): InternalAudioTrack {
        val manager = checkNotNull(playerManager) { "Invidious source manager has no audio player manager" }
        val item = try {
            manager.loadItemSync(streamUrl)
        } catch (error: FriendlyException) {
            val host = runCatching { URI.create(streamUrl).host }.getOrNull() ?: "unknown"
            // A rejected proxied URL will be rejected again with a fresh signature; retrying only
            // hammers the instance, so advance to the next track immediately.
            throw NonRetryableTrackException(
                "Invidious stream from $host is not playable: ${error.message}",
                error,
            )
        }
        return when (item) {
            is InternalAudioTrack -> item
            else -> throw NonRetryableTrackException("Invidious stream is not playable")
        }
    }

    override fun isTrackEncodable(track: AudioTrack): Boolean = true

    // The track info already carries the canonical YouTube URL, from which the video id is decoded.
    override fun encodeTrack(track: AudioTrack, output: DataOutput) = Unit

    override fun decodeTrack(trackInfo: AudioTrackInfo, input: DataInput): AudioTrack =
        InvidiousAudioTrack(trackInfo, this, videoIdFrom(trackInfo.identifier))

    override fun shutdown() = api.close()

    override fun configureRequests(configurator: Function<RequestConfig, RequestConfig>) =
        api.configureRequests(configurator)

    override fun configureBuilder(configurator: Consumer<HttpClientBuilder>) =
        api.configureBuilder(configurator)

    private fun loadVideo(target: InvidiousTarget.Video): InvidiousAudioTrack {
        val video = api.getVideo(target.videoId)
        val info = AudioTrackInfo(
            video.title.ifBlank { target.videoId },
            video.author.ifBlank { "Invidious" },
            video.lengthMillis,
            target.canonicalUri,
            false,
            target.canonicalUri,
            video.artworkUrl,
            null,
        )
        return InvidiousAudioTrack(info, this, target.videoId)
    }

    private fun loadSearch(query: String): AudioItem {
        val tracks = api.search(query)
            .filter { it.videoId.isNotBlank() && (it.type.isBlank() || it.isVideo) }
            .map { it.toTrack() }
        return BasicAudioPlaylist(SEARCH_PLAYLIST_PREFIX + query, tracks, null, true)
    }

    private fun loadPlaylist(target: InvidiousTarget.Playlist): AudioItem {
        val playlist = api.getPlaylist(target.playlistId)
        val tracks = playlist.videos.filter { it.videoId.isNotBlank() }.map { it.toTrack() }
        val title = playlist.title.ifBlank { DEFAULT_PLAYLIST_TITLE }
        return ExtendedAudioPlaylist(
            title,
            tracks,
            PLAYLIST,
            target.sourceUrl,
            null,
            playlist.author.ifBlank { null },
            tracks.size,
        )
    }

    /** One request only: the first page. The API's `continuation` token is intentionally ignored. */
    private fun loadChannel(target: InvidiousTarget.Channel): AudioItem {
        val channelId = api.resolveChannelId(target)
        val videos = api.getChannelVideos(channelId).videos
        val tracks = videos
            .filter { it.videoId.isNotBlank() && (it.type.isBlank() || it.isVideo) }
            .map { it.toTrack() }
        val author = videos.firstOrNull()?.displayAuthor()
        val title = author?.let { CHANNEL_PLAYLIST_PREFIX + it } ?: CHANNEL_PLAYLIST_PREFIX + channelId
        return ExtendedAudioPlaylist(
            title,
            tracks,
            PLAYLIST,
            target.sourceUrl,
            null,
            author,
            tracks.size,
        )
    }

    private fun InvidiousSearchResult.toTrack(): InvidiousAudioTrack {
        val uri = InvidiousIdentifierParser.canonicalUri(videoId)
        val info = AudioTrackInfo(displayTitle(), displayAuthor(), lengthMillis, uri, false, uri)
        return InvidiousAudioTrack(info, this@InvidiousSourceManager, videoId)
    }

    private fun invidiousHost(): String? = baseUrl.invidiousHost()

    private fun videoIdFrom(identifier: String): String {
        val videoId = (InvidiousIdentifierParser.parse(identifier) as? InvidiousTarget.Video)?.videoId
        if (videoId == null) {
            LOG.warn("Cannot recover an Invidious video id from '{}'; the decoded track may be unplayable", identifier)
        }
        return videoId ?: identifier
    }
}
