package es.wokis.player.engine

import com.sedmelluq.discord.lavaplayer.filter.PcmFilterFactory
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventListener
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.delay
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Shared seams for the [LavaPlayerEngine] tests.
 *
 * [EngineHarness] wires a strict MockK [AudioPlayerManager] to a [FakeAudioPlayer] and a mocked
 * track catalogue, so each test only expresses the scenario it cares about. [FakeAudioPlayer]
 * keeps the start failures as explicit seams ([FakeAudioPlayer.startTrackError] and
 * [FakeAudioPlayer.startTrackResult]) because the queue-stuck cases must prove the engine recovers
 * from a provider that crashes or refuses a track.
 */

/** Polls [condition] until it holds, failing the test once [timeoutMillis] elapse. */
internal suspend fun awaitUntil(timeoutMillis: Long = 2_000, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (!condition()) {
        if (System.nanoTime() > deadline) {
            error("Condition was not met within ${timeoutMillis}ms")
        }
        delay(5)
    }
}

internal class EngineHarness : AutoCloseable {
    val player = FakeAudioPlayer()
    val manager: AudioPlayerManager = mockk()
    private val tracks = mutableMapOf<String, AudioTrack>()
    val engine: LavaPlayerEngine

    init {
        every { manager.createPlayer() } returns player
        every { manager.shutdown() } just Runs
        engine = LavaPlayerEngine(manager, ownsManager = true)
        every { manager.loadItemOrdered(any(), any<String>(), any()) } answers {
            val input = secondArg<String>()
            val handler = thirdArg<AudioLoadResultHandler>()
            handler.trackLoaded(tracks.getValue(input))
            CompletableFuture.completedFuture(null)
        }
        every { manager.loadItemSync(any<String>()) } answers {
            tracks.getValue(firstArg())
        }
    }

    fun track(
        identifier: String,
        title: String = identifier,
        positionProvider: () -> Long = { 0L },
    ): AudioTrack {
        val info =
            AudioTrackInfo(title, "author", 1_000L, identifier, false, "https://example/$identifier", null, null)
        val sourceManager = mockk<AudioSourceManager> {
            every { sourceName } returns "test"
        }
        val clone = mockk<AudioTrack>()
        every { clone.info } returns info
        every { clone.identifier } returns identifier
        every { clone.position } returns 0L
        every { clone.sourceManager } returns sourceManager
        val track = mockk<AudioTrack>()
        every { track.info } returns info
        every { track.identifier } returns identifier
        every { track.position } answers { positionProvider() }
        every { track.duration } returns 1_000L
        every { track.sourceManager } returns sourceManager
        every { track.makeClone() } returns clone
        tracks[identifier] = track
        return track
    }

    override fun close() {
        engine.close()
    }
}

internal class FakeAudioPlayer : AudioPlayer {
    var currentTrack: AudioTrack? = null
    var pausedState: Boolean = false
    var destroyed: Boolean = false
    val startedTracks = mutableListOf<AudioTrack>()
    val listeners = mutableListOf<AudioEventListener>()
    var frameProvider: () -> AudioFrame? = { null }
    var provideCalls: Int = 0

    /** When set, [startTrack] throws it instead of starting, modelling a provider crash. */
    var startTrackError: Throwable? = null

    /** When set, [startTrack] returns it; `false` models a player that refuses the track. */
    var startTrackResult: Boolean? = null

    override fun getPlayingTrack(): AudioTrack? = currentTrack

    override fun playTrack(track: AudioTrack?) {
        currentTrack = track
    }

    override fun startTrack(track: AudioTrack?, noInterrupt: Boolean): Boolean {
        track ?: return false
        startTrackError?.let { throw it }
        startTrackResult?.let { result ->
            if (result) {
                startedTracks += track
                currentTrack = track
            }
            return result
        }
        startedTracks += track
        currentTrack = track
        return true
    }

    override fun stopTrack() {
        currentTrack = null
    }

    override fun getVolume(): Int = 100

    override fun setVolume(volume: Int) = Unit

    override fun setFilterFactory(factory: PcmFilterFactory?) = Unit

    override fun setFrameBufferDuration(duration: Int?) = Unit

    override fun isPaused(): Boolean = pausedState

    override fun setPaused(value: Boolean) {
        pausedState = value
    }

    override fun destroy() {
        destroyed = true
        currentTrack = null
    }

    override fun addListener(listener: AudioEventListener) {
        listeners += listener
    }

    override fun removeListener(listener: AudioEventListener) {
        listeners -= listener
    }

    override fun checkCleanup(threshold: Long) = Unit

    override fun provide(): AudioFrame? {
        provideCalls++
        return frameProvider()
    }

    override fun provide(timeout: Long, unit: TimeUnit): AudioFrame? {
        provideCalls++
        return frameProvider()
    }

    override fun provide(targetFrame: MutableAudioFrame): Boolean = false

    override fun provide(targetFrame: MutableAudioFrame, timeout: Long, unit: TimeUnit): Boolean = false
}
