package es.wokis.commands.player

import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import es.wokis.localization.PlayerMessageKeys
import es.wokis.player.PlayerMessagePermanentFailure
import es.wokis.player.engine.event.PlayerEvent
import es.wokis.player.engine.model.PlayerSnapshot
import es.wokis.player.engine.model.PlayerTrack
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Embed conflation, failure classification and content-connect contract of
 * [PlayerMessageCoordinator].
 *
 * These cases pin the Kord-parity behavior behind the stress fixes: a burst of embed updates
 * collapses into one trailing edit that renders the live engine snapshot, chat announcements stay
 * per-event and independent from embed backpressure, only permanent edit failures drop the tracked
 * message, and a content command loads before it joins — non-fatally and with a latest-wins join —
 * while a load failure or timeout never joins at all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerMessageCoordinatorResilienceTest {

    @Test
    fun `Given an in-flight embed edit When a burst of updates arrives Then coalesce into one trailing edit with the live snapshot`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            val editsBeforeBurst = fixture.editedViews.size
            val gate = CompletableDeferred<Unit>()
            fixture.viewCreationGate = { gate.await() }

            // A burst with distinct payloads: none of them may win over the engine's live state.
            repeat(5) { index ->
                fixture.snapshotValue = PlayerSnapshot(current = track(title = "Event $index"), hasActiveTrack = true)
                fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            }
            advanceUntilIdle()
            assertEquals(
                editsBeforeBurst,
                fixture.editedViews.size,
                "the in-flight edit must hold the window while the burst collapses into one signal",
            )

            val live = PlayerSnapshot(current = track(title = "Live"), hasActiveTrack = true)
            fixture.snapshotValue = live
            fixture.viewCreationGate = null
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                editsBeforeBurst + 2,
                fixture.editedViews.size,
                "one in-flight edit plus exactly one trailing edit for the whole burst",
            )
            assertEquals(live, fixture.viewSnapshots.last(), "the trailing edit must render the live snapshot")
        }

    @Test
    fun `Given a stalled embed edit When queue announcements arrive Then every announcement is sent and none is conflated`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            val editsBeforeBurst = fixture.editedViews.size
            val textsBeforeBurst = fixture.sentTexts.size
            val gate = CompletableDeferred<Unit>()
            fixture.viewCreationGate = { gate.await() }

            // Hold one embed edit in flight, then announce three queue changes.
            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Edited"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            advanceUntilIdle()
            listOf("One", "Two", "Three").forEach { title ->
                fixture.emit(PlayerEvent.TrackQueued(track(title = title), addToFront = false, uri = null))
            }
            advanceUntilIdle()

            assertEquals(
                textsBeforeBurst + 3,
                fixture.sentTexts.size,
                "chat announcements must stay per-event while the embed edit is stalled",
            )
            assertEquals(
                listOf(
                    english(PlayerMessageKeys.ADDED_TRACK_TO_QUEUE, "Artist - One"),
                    english(PlayerMessageKeys.ADDED_TRACK_TO_QUEUE, "Artist - Two"),
                    english(PlayerMessageKeys.ADDED_TRACK_TO_QUEUE, "Artist - Three"),
                ),
                fixture.sentTexts.takeLast(3),
                "the announcements must not be merged or reordered",
            )
            assertEquals(
                editsBeforeBurst,
                fixture.editedViews.size,
                "the stalled embed must not consume more than one signal",
            )

            fixture.viewCreationGate = null
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                editsBeforeBurst + 1,
                fixture.editedViews.size,
                "only the single embed signal renders; the chat events never enqueue an embed edit",
            )
        }

    @Test
    fun `Given a transient embed failure Then keep the ids and retry on the next coalesced signal`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            val editsBeforeFailure = fixture.editedViews.size
            fixture.viewEditFailure = IllegalStateException("429 Too Many Requests")

            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Retry"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            advanceUntilIdle()

            assertEquals(
                fixture.playerChannelId,
                fixture.currentPlayerChannelId(),
                "a retryable failure must keep the player channel id",
            )
            assertEquals(
                fixture.messageId,
                fixture.currentPlayerMessageId(),
                "a retryable failure must keep the player message id",
            )
            assertEquals(editsBeforeFailure, fixture.editedViews.size, "the failed attempt never reaches the port")

            fixture.viewEditFailure = null
            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Retried"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            advanceUntilIdle()

            assertEquals(
                editsBeforeFailure + 1,
                fixture.editedViews.size,
                "the next coalesced signal must retry the edit with the same handle",
            )
        }

    @Test
    fun `Given a permanent embed failure Then drop the ids and rebuild them on the next player command`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            fixture.viewEditFailure = PlayerMessagePermanentFailure("Unknown Message")

            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Gone"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            advanceUntilIdle()

            assertNull(fixture.currentPlayerChannelId(), "an unknown message must drop the channel id")
            assertNull(fixture.currentPlayerMessageId(), "an unknown message must drop the message id")

            fixture.viewEditFailure = null
            val reply = fixture.ensurePlayerView()
            advanceUntilIdle()

            assertEquals(english(PlayerMessageKeys.PLAYER_CHANNEL_CREATED, PLAYER_CHANNEL_ID), reply)
            assertEquals(fixture.playerChannelId, fixture.currentPlayerChannelId())
            assertEquals(fixture.messageId, fixture.currentPlayerMessageId())
        }

    @Test
    fun `Given a deleted player channel When the embed update runs Then drop the ids and rebuild on the next player command`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            val announcements = fixture.sentTexts.toList()

            // The adapter classifies the null channel on edit as permanent with a value-free message;
            // the coordinator only sees the neutral type, so this stands in for that classification.
            fixture.viewEditFailure = PlayerMessagePermanentFailure(
                "The requested player text channel is not available to the bot",
            )
            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Gone"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            advanceUntilIdle()

            assertNull(fixture.currentPlayerChannelId(), "a deleted player channel must drop the channel id")
            assertNull(fixture.currentPlayerMessageId(), "a deleted player channel must drop the message id")
            assertEquals(announcements, fixture.sentTexts, "a permanent loss is logged, never chatted")

            // The chat loop is a separate coroutine and must keep serving events after the drop.
            fixture.emit(PlayerEvent.NoMatches("after the channel vanished"))
            advanceUntilIdle()
            assertEquals(
                announcements + listOf(english(PlayerMessageKeys.NO_MATCHES, "after the channel vanished")),
                fixture.sentTexts,
            )

            fixture.viewEditFailure = null
            val reply = fixture.ensurePlayerView()
            advanceUntilIdle()

            assertEquals(english(PlayerMessageKeys.PLAYER_CHANNEL_CREATED, PLAYER_CHANNEL_ID), reply)
            assertEquals(fixture.playerChannelId, fixture.currentPlayerChannelId())
            assertEquals(fixture.messageId, fixture.currentPlayerMessageId())
        }

    @Test
    fun `Given a cancelled embed collector When the restart delay elapses Then embed updates resume and chat was unaffected`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            val editsBeforeRetirement = fixture.editedViews.size
            var attempts = 0
            fixture.viewCreationGate = { attempts++ }
            fixture.viewCreationFailure = CancellationException("collector retired once")

            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Cancelled"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            runCurrent()

            assertEquals(1, attempts, "the cancelled render must run once and retire the collector")
            assertEquals(editsBeforeRetirement, fixture.editedViews.size, "a cancellation must not reach the port")

            // The per-event chat loop is supervised separately, so it keeps announcing meanwhile.
            fixture.viewCreationFailure = null
            fixture.emit(PlayerEvent.NoMatches("chat survives"))
            runCurrent()
            assertEquals(listOf(english(PlayerMessageKeys.NO_MATCHES, "chat survives")), fixture.sentTexts)

            // The retired collector parks the next signal and renders nothing during the delay.
            fixture.snapshotValue = PlayerSnapshot(current = track(title = "Parked"), hasActiveTrack = true)
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            runCurrent()
            advanceTimeBy(EMBED_COLLECTOR_RESTART_DELAY_MILLIS - 1)
            runCurrent()

            assertEquals(1, attempts, "no restart may run before the documented delay elapses")
            assertEquals(
                editsBeforeRetirement,
                fixture.editedViews.size,
                "the parked signal must not render while the collector is retired",
            )

            // Crossing the boundary by exactly one millisecond runs the single delayed restart.
            val live = PlayerSnapshot(current = track(title = "Restarted"), hasActiveTrack = true)
            fixture.snapshotValue = live
            advanceTimeBy(1L)
            runCurrent()

            assertEquals(2, attempts, "the restart must consume the parked signal exactly once")
            assertEquals(
                editsBeforeRetirement + 1,
                fixture.editedViews.size,
                "embed updates must resume after the restart",
            )
            assertEquals(live, fixture.viewSnapshots.last(), "the resumed edit must render the live snapshot")
            assertEquals(fixture.playerChannelId, fixture.currentPlayerChannelId(), "a cancellation keeps the handle")
        }

    @Test
    fun `Given a port that always cancels When signals keep arriving Then restarts stay bounded and chat keeps flowing`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            var attempts = 0
            fixture.viewCreationGate = { attempts++ }
            fixture.viewCreationFailure = CancellationException("port always cancels")

            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            runCurrent()
            assertEquals(1, attempts)

            repeat(3) { index ->
                // A signal arriving during the delay is parked: landing one millisecond before the
                // boundary must not produce an attempt.
                fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
                runCurrent()
                assertEquals(index + 1, attempts, "a retired collector must never retry eagerly")

                fixture.emit(PlayerEvent.NoMatches("chat $index"))
                runCurrent()
                advanceTimeBy(EMBED_COLLECTOR_RESTART_DELAY_MILLIS - 1)
                runCurrent()
                assertEquals(
                    index + 1,
                    attempts,
                    "a persistently cancelling port must stay bounded to one attempt per restart window",
                )

                // Crossing the boundary by exactly one millisecond runs the single delayed restart.
                advanceTimeBy(1L)
                runCurrent()
                assertEquals(index + 2, attempts, "exactly one restarted attempt per delay")
            }

            assertEquals(
                listOf(
                    english(PlayerMessageKeys.NO_MATCHES, "chat 0"),
                    english(PlayerMessageKeys.NO_MATCHES, "chat 1"),
                    english(PlayerMessageKeys.NO_MATCHES, "chat 2"),
                ),
                fixture.sentTexts,
                "chat must keep flowing while the embed collector keeps failing",
            )
            assertEquals(fixture.playerChannelId, fixture.currentPlayerChannelId())
            assertEquals(fixture.messageId, fixture.currentPlayerMessageId())
        }

    @Test
    fun `Given a retired collector When the coordinator closes Then no restart renders another embed`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand()
            fixture.ensurePlayerView()
            advanceUntilIdle()
            val editsBeforeClose = fixture.editedViews.size
            var attempts = 0
            fixture.viewCreationGate = { attempts++ }
            fixture.viewCreationFailure = CancellationException("collector retired")

            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            runCurrent()
            assertEquals(1, attempts)

            // close() sets the stop flag before it closes the signal, so the loop must not restart.
            fixture.close()
            fixture.emit(PlayerEvent.QueueChanged(fixture.snapshotValue))
            advanceTimeBy(EMBED_COLLECTOR_RESTART_DELAY_MILLIS * 2)
            runCurrent()

            assertEquals(1, attempts, "a closed coordinator must never restart the embed collector")
            assertEquals(editsBeforeClose, fixture.editedViews.size, "no embed may render after close")
        }

    @Test
    fun `Given a scheduled leave When a content command loads and connects Then cancel the leave and record the channel`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot()
            fixture.recordCommand()
            fixture.emit(PlayerEvent.TrackEnded(queueEmpty = true))
            runCurrent()

            fixture.coordinator.loadAndConnect(fixture.target) {}
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            advanceUntilIdle()

            assertEquals(0, fixture.leaveCalls, "a content connect must cancel the pending leave")
            assertEquals(listOf(fixture.target), fixture.eventsPort.connected)
        }

    @Test
    fun `Given a content connect Then the next now playing resolves the connected channel name`() =
        resilienceTest { fixture ->
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.recordCommand(channelName = "Stale name")

            fixture.coordinator.loadAndConnect(fixture.target) {}
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            advanceUntilIdle()
            fixture.emit(PlayerEvent.TrackStarted(track()))
            advanceUntilIdle()

            assertEquals(
                english(PlayerMessageKeys.NOW_PLAYING, "Artist - Song", "General"),
                fixture.sentTexts.single(),
            )
            coVerify(exactly = 1) { fixture.voiceTargets.channelName(ChannelId(VOICE_CHANNEL_ID.toULong())) }
        }

    @Test
    fun `Given a refused content connect Then announce the refusal without throwing`() =
        resilienceTest { fixture ->
            fixture.recordCommand()
            fixture.eventsPort.connectResult = false

            fixture.coordinator.loadAndConnect(fixture.target) {}
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            advanceUntilIdle()

            assertEquals(listOf(english(PlayerMessageKeys.PLAYER_VOICE_SESSION_REFUSED)), fixture.sentTexts)
        }

    @Test
    fun `Given a refused content connect with a live track Then stop the engine once and announce the refusal once`() =
        resilienceTest { fixture ->
            // Given: a content load whose voice session is refused while a track is already live.
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            fixture.eventsPort.connectResult = false
            coEvery { fixture.engine.stop() } returns true
            fixture.recordCommand()

            // When: the content command loads and then tries to join voice.
            fixture.coordinator.loadAndConnect(fixture.target) {}
            advanceUntilIdle()

            // Then: the ghost track rolls back exactly once and the refusal is announced exactly once.
            coVerify(exactly = 1) { fixture.engine.stop() }
            assertEquals(
                listOf(english(PlayerMessageKeys.PLAYER_VOICE_SESSION_REFUSED)),
                fixture.sentTexts,
            )
        }

    @Test
    fun `Given a content connect that throws Then surface the safe failure without throwing`() =
        resilienceTest { fixture ->
            fixture.recordCommand()
            fixture.eventsPort.connectFailure = IllegalStateException("gateway boom")

            fixture.coordinator.loadAndConnect(fixture.target) {}
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            advanceUntilIdle()

            assertEquals(listOf(english(PlayerMessageKeys.PLAYER_VOICE_CONNECTION_FAILED)), fixture.sentTexts)
        }

    @Test
    fun `Given a load that throws When a content command runs Then never join voice or announce a second message`() =
        resilienceTest { fixture ->
            fixture.recordCommand()

            fixture.coordinator.loadAndConnect(fixture.target) { throw IllegalStateException("provider boom") }
            advanceUntilIdle()

            assertTrue(fixture.eventsPort.connected.isEmpty(), "a failed load must never join voice")
            assertTrue(fixture.sentTexts.isEmpty(), "the load failure must not add a second message")
        }

    @Test
    fun `Given a content load that never becomes active When the timeout elapses Then announce the load timeout`() =
        resilienceTest { fixture ->
            fixture.recordCommand()

            fixture.coordinator.loadAndConnect(fixture.target) {}
            advanceTimeBy(LOAD_START_TIMEOUT_MILLIS - 1)
            runCurrent()

            assertTrue(fixture.sentTexts.isEmpty(), "the join must wait the full timeout")
            assertTrue(fixture.eventsPort.connected.isEmpty())

            advanceTimeBy(1L)
            runCurrent()

            assertEquals(listOf(english(PlayerMessageKeys.PLAYER_LOAD_TIMEOUT)), fixture.sentTexts)
            assertTrue(fixture.eventsPort.connected.isEmpty(), "a timed-out load must never join voice")
        }

    @Test
    fun `Given a join waiting for an earlier load When a newer voice intent arrives Then only the newest connects`() =
        resilienceTest { fixture ->
            fixture.recordCommand()
            val newer = PlayerVoiceTarget(
                channelId = ChannelId(NEWER_VOICE_CHANNEL_ID.toULong()),
                channelName = "Other",
            )

            // The first intent's join parks on a load that has not started a track yet.
            fixture.coordinator.loadAndConnect(fixture.target) {}
            runCurrent()
            fixture.coordinator.loadAndConnect(newer) {}
            runCurrent()

            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            advanceUntilIdle()

            assertEquals(listOf(newer), fixture.eventsPort.connected, "the superseded join must never connect")
            assertTrue(fixture.sentTexts.isEmpty(), "a superseded join must not announce a timeout")
        }

    @Test
    fun `Given a join waiting for its load When the coordinator closes Then the join is cancelled`() =
        resilienceTest { fixture ->
            fixture.recordCommand()
            fixture.coordinator.loadAndConnect(fixture.target) {}
            runCurrent()

            fixture.close()
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            advanceUntilIdle()

            assertTrue(fixture.eventsPort.connected.isEmpty(), "a closed coordinator must never join voice")
            assertTrue(fixture.sentTexts.isEmpty())
        }

    private fun resilienceTest(block: suspend TestScope.(PlayerMessageCoordinatorFixture) -> Unit) = runTest {
        val fixture = PlayerMessageCoordinatorFixture(this, expected)
        runCurrent()
        try {
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    private suspend fun english(key: String, vararg arguments: Any): String =
        if (arguments.isEmpty()) {
            expected.getString(key = key)
        } else {
            expected.getStringFormat(key = key, arguments = arguments)
        }

    private fun track(title: String = "Song"): PlayerTrack = PlayerTrack(
        identifier = title,
        title = title,
        author = "Artist",
    )

    private class EmptyLocaleRepository : LocaleRepository {

        override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = null

        override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
            error("the coordinator must not persist a guild locale")

        override suspend fun removeGuildLocale(guildId: GuildId) =
            error("the coordinator must not persist a guild locale")

        override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
    }

    private companion object {
        private const val PLAYER_CHANNEL_ID = 77L
        private const val VOICE_CHANNEL_ID = 99L
        private const val NEWER_VOICE_CHANNEL_ID = 100L

        /** Mirrors the coordinator's private restart delay; the loop must wait exactly this long. */
        private const val EMBED_COLLECTOR_RESTART_DELAY_MILLIS = 1_000L

        /** Mirrors the coordinator's private load-start wait; the join must time out exactly here. */
        private const val LOAD_START_TIMEOUT_MILLIS = 30_000L

        private val expected = GuildLocalizationService(
            getGuildLocaleUseCase = GetGuildLocaleUseCase(EmptyLocaleRepository()),
            catalog = LocalizationCatalog.load(),
        )
    }
}
