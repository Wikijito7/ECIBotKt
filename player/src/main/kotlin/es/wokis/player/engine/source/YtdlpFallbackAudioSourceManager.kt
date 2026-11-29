package es.wokis.player.engine.source

import com.github.topi314.lavasrc.ytdlp.YtdlpAudioSourceManager
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.track.AudioItem
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import org.slf4j.LoggerFactory

/**
 * yt-dlp provider that never aborts the source chain: a subprocess failure (missing binary, bot
 * check, broken extraction) returns `null` so [LavaAudioPlayerManagers] falls through to the v2
 * YouTube provider and its Tv OAuth client.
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

    override fun loadItem(manager: AudioPlayerManager, reference: AudioReference): AudioItem? =
        try {
            super.loadItem(manager, reference)
        } catch (exception: RuntimeException) {
            // FriendlyException extends RuntimeException, so bot checks and process start failures
            // are both covered. Returning null hands the reference to the next provider.
            log.warn("yt-dlp could not resolve {}: {}", reference.identifier, exception.message)
            null
        }

    private companion object {
        private val log = LoggerFactory.getLogger(YtdlpFallbackAudioSourceManager::class.java)
    }
}
