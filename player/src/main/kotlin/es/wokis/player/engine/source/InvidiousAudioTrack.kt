package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor

/** Resolves a fresh Invidious stream URL at playback time, then delegates decoding to lavaplayer. */
internal class InvidiousAudioTrack(
    trackInfo: AudioTrackInfo,
    private val sourceManager: InvidiousSourceManager,
    initialVideoId: String = "",
) : DelegatedAudioTrack(trackInfo) {

    var videoId: String = initialVideoId
        private set

    init {
        if (this.videoId.isBlank()) {
            this.videoId = (InvidiousIdentifierParser.parse(trackInfo.identifier) as? InvidiousTarget.Video)?.videoId
                .orEmpty()
        }
    }

    override fun process(localExecutor: LocalAudioTrackExecutor) {
        val streamUrl = sourceManager.resolveAudioUrl(videoId)
        processDelegate(sourceManager.loadDelegate(streamUrl), localExecutor)
    }

    override fun makeShallowClone(): AudioTrack = InvidiousAudioTrack(trackInfo, sourceManager, videoId)

    override fun getSourceManager(): AudioSourceManager = sourceManager
}
