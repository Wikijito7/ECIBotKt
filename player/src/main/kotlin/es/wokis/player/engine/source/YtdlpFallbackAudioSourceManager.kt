package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ytdlp.YtdlpAudioSourceManager
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.track.AudioItem
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import org.slf4j.LoggerFactory

/**
 * yt-dlp provider that never aborts the source chain on a subprocess failure: a missing binary,
 * bot check or broken extraction throws inside yt-dlp and is converted to `null` here, so
 * [LavaAudioPlayerManagers] falls through to the v2 YouTube provider and its Tv OAuth client.
 *
 * Known limitation: an empty yt-dlp result is not an exception. The base manager then returns a
 * non-null [AudioReference.NO_TRACK], which ends the chain and prevents the v2 provider from being
 * consulted. This wrapper intentionally does not rewrite that case; it is reported as-is.
 */
internal class YtdlpFallbackAudioSourceManager(
    path: String,
    searchLimit: Int,
    mixPlaylistLoadLimit: Int,
    playlistLoadLimit: Int,
    customLoadArgs: Array<String>,
    customPlaybackArgs: Array<String>,
) : YtdlpAudioSourceManager(
    path,
    searchLimit,
    mixPlaylistLoadLimit,
    playlistLoadLimit,
    customLoadArgs,
    customPlaybackArgs,
) {

    /**
     * Intentional LSP weakening: `null` is the source-chain signal, not a missing value.
     */
    override fun loadItem(manager: AudioPlayerManager, reference: AudioReference): AudioItem? =
        try {
            super.loadItem(manager, reference)
        } catch (exception: RuntimeException) {
            // FriendlyException extends RuntimeException, so bot checks and process start failures
            // are both covered. Returning null hands the reference to the next provider.
            log.warn("yt-dlp could not resolve {}: {}", reference.identifier, exception.message, exception)
            null
        }

    private companion object {
        private val log = LoggerFactory.getLogger(YtdlpFallbackAudioSourceManager::class.java)
    }
}
