package es.wokis.player.engine

import com.sedmelluq.discord.lavaplayer.player.event.TrackEndEvent
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason
import es.wokis.player.engine.audio.PlayerAudioState
import es.wokis.player.engine.event.PlayerEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression coverage for the queue-stuck paths: a start that reports `false` or throws, a retry
 * that cannot start, and a pause flag that must not survive into the next track.
 *
 * Every case proves the engine clears the ghost current track, leaves the audio stream terminal and
 * can start the next queued track, so playback never latches on a dead start.
 */
class LavaPlayerEngineQueueStuckTest {

    @Test
    fun `Given a start that reports false When the next track plays Then current is cleared and a new load starts`() =
        runBlocking {
            val harness = EngineHarness()
            harness.track("one")
            harness.track("two")
            val events = CopyOnWriteArrayList<PlayerEvent>()
            val subscribed = CompletableDeferred<Unit>()
            val collector = launch(Dispatchers.Default) {
                harness.engine.events.onStart { subscribed.complete(Unit) }.collect { events += it }
            }
            try {
                subscribed.await()
                harness.player.startTrackResult = false

                harness.engine.loadAndPlay("one")

                awaitUntil {
                    harness.engine.snapshot().current == null &&
                        events.any { it is PlayerEvent.PlaybackFailed } &&
                        events.any { it is PlayerEvent.QueueChanged }
                }
                val snapshot = harness.engine.snapshot()
                assertNull(snapshot.current, "a start that never happened must not leave a ghost current track")
                assertFalse(snapshot.hasActiveTrack)
                assertTrue(events.any { it is PlayerEvent.QueueChanged }, "the failed start must publish the new queue")
                assertEquals(
                    PlayerAudioState.Ended,
                    harness.engine.audioStream().next(),
                    "a failed start must leave the stream terminal so playback does not latch",
                )
                assertTrue(harness.player.startedTracks.none { it.identifier == "one" })

                // Then: the next enqueue can start playback again.
                harness.player.startTrackResult = null
                harness.engine.loadAndPlay("two")
                awaitUntil { harness.engine.snapshot().current?.identifier == "two" }
                assertEquals("two", harness.engine.snapshot().current?.identifier)
                assertTrue(harness.engine.snapshot().hasActiveTrack)
                assertNotEquals(
                    PlayerAudioState.Ended,
                    harness.engine.audioStream().next(),
                    "a successful start must clear the terminal flag",
                )
            } finally {
                collector.cancelAndJoin()
                harness.close()
            }
        }

    @Test
    fun `Given a start that throws When the next track plays Then current is cleared and the failure is reported`() =
        runBlocking {
            val harness = EngineHarness()
            harness.track("one")
            harness.track("two")
            val events = CopyOnWriteArrayList<PlayerEvent>()
            val subscribed = CompletableDeferred<Unit>()
            val collector = launch(Dispatchers.Default) {
                harness.engine.events.onStart { subscribed.complete(Unit) }.collect { events += it }
            }
            try {
                subscribed.await()
                harness.player.startTrackError = IllegalStateException("start boom")

                harness.engine.loadAndPlay("one")

                awaitUntil {
                    harness.engine.snapshot().current == null &&
                        events.any { it is PlayerEvent.PlaybackFailed } &&
                        events.any { it is PlayerEvent.QueueChanged }
                }
                assertNull(harness.engine.snapshot().current)
                assertEquals(
                    "start boom",
                    events.filterIsInstance<PlayerEvent.PlaybackFailed>().single().message,
                )
                assertTrue(events.any { it is PlayerEvent.QueueChanged })
                assertEquals(PlayerAudioState.Ended, harness.engine.audioStream().next())

                harness.player.startTrackError = null
                harness.engine.loadAndPlay("two")
                awaitUntil { harness.engine.snapshot().current?.identifier == "two" }
            } finally {
                collector.cancelAndJoin()
                harness.close()
            }
        }

    @Test
    fun `Given a retryable end When the retry cannot start Then current is cleared and a new load starts`() = runBlocking {
        val harness = EngineHarness()
        val track = harness.track("one")
        harness.track("two")
        val events = CopyOnWriteArrayList<PlayerEvent>()
        val subscribed = CompletableDeferred<Unit>()
        val collector = launch(Dispatchers.Default) {
            harness.engine.events.onStart { subscribed.complete(Unit) }.collect { events += it }
        }
        try {
            subscribed.await()
            harness.engine.loadAndPlay("one")
            awaitUntil { harness.engine.snapshot().current?.identifier == "one" }
            harness.player.startTrackError = IllegalStateException("retry boom")

            harness.player.listeners.single()
                .onEvent(TrackEndEvent(harness.player, track, AudioTrackEndReason.LOAD_FAILED))

            awaitUntil(4_000) {
                harness.engine.snapshot().current == null &&
                    events.any { it is PlayerEvent.PlaybackFailed } &&
                    events.any { it is PlayerEvent.QueueChanged }
            }
            assertNull(harness.engine.snapshot().current, "a failed retry must not keep the ghost current track")
            assertEquals(
                "retry boom",
                events.filterIsInstance<PlayerEvent.PlaybackFailed>().single().message,
            )
            assertTrue(events.filterIsInstance<PlayerEvent.QueueChanged>().isNotEmpty())
            assertEquals(
                PlayerAudioState.Ended,
                harness.engine.audioStream().next(),
                "a failed retry must leave the stream terminal",
            )

            harness.player.startTrackError = null
            harness.engine.loadAndPlay("two")
            awaitUntil { harness.engine.snapshot().current?.identifier == "two" }
            assertNotEquals(PlayerAudioState.Ended, harness.engine.audioStream().next())
        } finally {
            collector.cancelAndJoin()
            harness.close()
        }
    }

    @Test
    fun `Given a paused track When stop runs Then the pause is cleared`() = runBlocking {
        val harness = EngineHarness()
        harness.track("one")
        try {
            harness.engine.loadAndPlay("one")
            awaitUntil { harness.engine.snapshot().current != null }
            assertTrue(harness.engine.pause())
            assertTrue(harness.engine.isPaused())
            assertTrue(harness.player.pausedState)

            assertTrue(harness.engine.stop())

            assertFalse(harness.engine.isPaused(), "stop must clear the engine pause flag")
            assertFalse(harness.engine.snapshot().paused)
            assertFalse(harness.player.pausedState, "stop must clear the player pause so the next load is audible")
        } finally {
            harness.close()
        }
    }

    @Test
    fun `Given a paused track that ended When a new track is enqueued Then it starts unpaused`() = runBlocking {
        val harness = EngineHarness()
        val track = harness.track("one")
        harness.track("two")
        try {
            harness.engine.loadAndPlay("one")
            awaitUntil { harness.engine.snapshot().current?.identifier == "one" }
            assertTrue(harness.engine.pause())
            assertTrue(harness.player.pausedState)

            // The paused track ends naturally: the paused flag stays on the idle engine.
            harness.player.listeners.single()
                .onEvent(TrackEndEvent(harness.player, track, AudioTrackEndReason.FINISHED))
            awaitUntil { harness.engine.snapshot().current == null }

            harness.engine.loadAndPlay("two")

            awaitUntil { harness.engine.snapshot().current?.identifier == "two" }
            assertFalse(harness.engine.isPaused(), "a stale pause must not survive into the next track")
            assertFalse(harness.engine.snapshot().paused)
            assertFalse(harness.player.pausedState, "the new track must not start silently paused")
        } finally {
            harness.close()
        }
    }
}
