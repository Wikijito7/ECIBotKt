package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor
import org.slf4j.LoggerFactory

private val LOG = LoggerFactory.getLogger(FallbackAudioTrack::class.java)

/** A primary track that switches to the next configured provider if playback fails. */
internal class FallbackAudioTrack(
    trackInfo: AudioTrackInfo,
    private val primary: InternalAudioTrack,
    private val coordinator: FallbackSourceManager,
    private val failed: AudioSourceManager,
) : DelegatedAudioTrack(trackInfo) {

    override fun process(localExecutor: LocalAudioTrackExecutor) {
        val fallback = try {
            processDelegate(primary, localExecutor)
            null
        } catch (error: FriendlyException) {
            LOG.warn(
                "Primary source '{}' failed to play '{}': {}. Trying the next provider",
                failed.sourceName,
                trackInfo.identifier,
                error.message,
            )
            coordinator.loadFallback(AudioReference(trackInfo.identifier, null), failed)
        }
        if (fallback == null) {
            LOG.warn("No fallback provider could play '{}' after '{}' failed", trackInfo.identifier, failed.sourceName)
        } else {
            check(fallback is InternalAudioTrack) { "A fallback provider returned a non-internal track" }
            processDelegate(fallback, localExecutor)
        }
    }

    override fun makeShallowClone(): AudioTrack = FallbackAudioTrack(
        trackInfo,
        primary.makeClone() as? InternalAudioTrack ?: primary,
        coordinator,
        failed,
    )

    override fun getSourceManager(): AudioSourceManager = primary.sourceManager
}
