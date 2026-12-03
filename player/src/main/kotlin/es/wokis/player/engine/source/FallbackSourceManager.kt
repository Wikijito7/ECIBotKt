package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ExtendedAudioPlaylist
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.io.HttpConfigurable
import com.sedmelluq.discord.lavaplayer.track.AudioItem
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.BasicAudioPlaylist
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack
import org.apache.http.client.config.RequestConfig
import org.apache.http.impl.client.HttpClientBuilder
import org.slf4j.LoggerFactory
import java.io.DataInput
import java.io.DataOutput
import java.util.function.Consumer
import java.util.function.Function

private val LOG = LoggerFactory.getLogger(FallbackSourceManager::class.java)

/**
 * Tries the configured providers in order. A provider that throws or returns no match hands the
 * reference to the next one, so a failing YouTube provider can fall through to Invidious (and a
 * failed Invidious playback can fall through to the next delegate).
 */
internal class FallbackSourceManager(
    val delegates: List<AudioSourceManager>,
) : AudioSourceManager, HttpConfigurable {

    @Volatile
    private var playerManager: AudioPlayerManager? = null

    init {
        require(delegates.isNotEmpty()) { "At least one delegate source manager is required" }
    }

    override fun getSourceName(): String = delegates.first().sourceName

    override fun loadItem(manager: AudioPlayerManager, reference: AudioReference): AudioItem? {
        playerManager = manager
        delegates.forEach { delegate ->
            val item = tryLoad(delegate, manager, reference) ?: return@forEach
            return when (item) {
                is AudioTrack -> wrap(item, delegate)
                is AudioPlaylist -> rebuildPlaylist(item, delegate)
                else -> item
            }
        }
        return null
    }

    /** Used by [FallbackAudioTrack] when the primary track fails during playback. */
    internal fun loadFallback(
        reference: AudioReference,
        failed: AudioSourceManager,
    ): AudioTrack? {
        val manager = playerManager ?: return null
        val start = delegates.indexOfFirst { it === failed } + 1
        delegates.drop(start).forEach { delegate ->
            val item = tryLoad(delegate, manager, reference) ?: return@forEach
            val track = when (item) {
                is AudioTrack -> item
                is AudioPlaylist -> item.selectedTrack ?: item.tracks.firstOrNull()
                else -> null
            } ?: return@forEach
            // Wrap so a failure in this delegate continues down the remaining chain.
            return wrap(track, delegate)
        }
        return null
    }

    private fun tryLoad(
        delegate: AudioSourceManager,
        manager: AudioPlayerManager,
        reference: AudioReference,
    ): AudioItem? = try {
        delegate.loadItem(manager, reference)
            ?.takeIf { it !== AudioReference.NO_TRACK }
    } catch (error: FriendlyException) {
        LOG.warn("Source '{}' could not load {}: {}", delegate.sourceName, reference.identifier, error.message)
        null
    }

    private fun rebuildPlaylist(playlist: AudioPlaylist, delegate: AudioSourceManager): AudioPlaylist {
        val tracks = playlist.tracks.map { track -> wrap(track, delegate) }
        return if (playlist is ExtendedAudioPlaylist) {
            ExtendedAudioPlaylist(
                playlist.name,
                tracks,
                playlist.type,
                playlist.url,
                playlist.artworkURL,
                playlist.author,
                playlist.totalTracks,
            )
        } else {
            BasicAudioPlaylist(playlist.name, tracks, playlist.selectedTrack, playlist.isSearchResult)
        }
    }

    private fun wrap(track: AudioTrack, delegate: AudioSourceManager): AudioTrack =
        if (track is InternalAudioTrack && delegates.last() !== delegate) {
            FallbackAudioTrack(track.info, track, this, delegate)
        } else {
            track
        }

    // Wrapped tracks carry their own source manager; this coordinator never serialises tracks.
    override fun isTrackEncodable(track: AudioTrack): Boolean = false

    override fun encodeTrack(track: AudioTrack, output: DataOutput) = Unit

    override fun decodeTrack(trackInfo: AudioTrackInfo, input: DataInput): AudioTrack? = null

    override fun shutdown() = delegates.forEach { it.shutdown() }

    override fun configureRequests(configurator: Function<RequestConfig, RequestConfig>) =
        delegates.filterIsInstance<HttpConfigurable>().forEach { it.configureRequests(configurator) }

    override fun configureBuilder(configurator: Consumer<HttpClientBuilder>) =
        delegates.filterIsInstance<HttpConfigurable>().forEach { it.configureBuilder(configurator) }
}
