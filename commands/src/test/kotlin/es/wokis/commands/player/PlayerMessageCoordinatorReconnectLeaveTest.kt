package es.wokis.commands.player

import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import es.wokis.localization.PlayerMessageKeys
import es.wokis.player.engine.event.PlayerEvent
import es.wokis.player.engine.model.PlayerSnapshot
import es.wokis.player.engine.model.PlayerTrack
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Regression coverage for the radio-stop -> reconnect zombie: an armed idle-leave timer must be
 * cancelled while a reconnect owns the session and must never call `onLeave` after a reconnect
 * preserved work. A connect refused by our own pending reconnect is not a foreign refusal, so the
 * coordinator must keep the engine untouched and announce the localized reconnecting hint.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerMessageCoordinatorReconnectLeaveTest {

    @Test
    fun `Given an armed idle leave timer When a reconnect starts Then cancel the timer and never leave`() =
        coordinatorTest { fixture ->
            // Given: an idle radio-end event armed the 10s leave timer.
            fixture.snapshotValue = PlayerSnapshot()
            fixture.recordCommand()
            fixture.emit(PlayerEvent.TrackEnded(queueEmpty = true))
            runCurrent()

            // When: the adapter reports a reconnect in flight.
            fixture.eventsPort.setReconnecting(true)
            runCurrent()
            advanceTimeBy(10_001L)
            runCurrent()

            // Then: the stale timer was cancelled and cannot stop the engine.
            assertEquals(0, fixture.leaveCalls, "a reconnect intent must cancel the armed idle leave")
            coVerify(exactly = 0) { fixture.engine.stop() }
        }

    @Test
    fun `Given a reconnect in progress When a track ends idle Then suppress scheduling a leave`() =
        coordinatorTest { fixture ->
            // Given: a reconnect owns the session while the engine is idle.
            fixture.snapshotValue = PlayerSnapshot()
            fixture.recordCommand()
            fixture.eventsPort.setReconnecting(true)
            runCurrent()

            // When: an idle TrackEnded arrives during that reconnect.
            fixture.emit(PlayerEvent.TrackEnded(queueEmpty = true))
            advanceTimeBy(10_001L)
            runCurrent()

            // Then: no leave timer was scheduled.
            assertEquals(0, fixture.leaveCalls, "an idle leave must be suppressed during reconnect")
            coVerify(exactly = 0) { fixture.engine.stop() }
        }

    @Test
    fun `Given an armed leave When a reconnect finishes with a preserved queue Then keep the queue and never stop`() =
        coordinatorTest { fixture ->
            // Given: the leave was armed by a radio end, then a reconnect starts.
            fixture.snapshotValue = PlayerSnapshot()
            fixture.recordCommand()
            fixture.emit(PlayerEvent.TrackEnded(queueEmpty = true))
            runCurrent()
            fixture.eventsPort.setReconnecting(true)
            runCurrent()

            // When: the reconnect finishes with the queue restored.
            val preservedQueue = listOf(track())
            fixture.snapshotValue = PlayerSnapshot(queue = preservedQueue)
            coEvery { fixture.engine.stop() } returns true
            fixture.eventsPort.setReconnecting(false)
            runCurrent()
            advanceTimeBy(10_001L)
            runCurrent()

            // Then: the queue survives and onLeave never stops the engine.
            assertEquals(0, fixture.leaveCalls)
            coVerify(exactly = 0) { fixture.engine.stop() }
            assertEquals(preservedQueue, fixture.engine.snapshot().queue)
        }

    @Test
    fun `Given a reconnect ended while still idle When the full leave delay elapses Then leave once`() =
        coordinatorTest { fixture ->
            // Given: an armed leave is cancelled by a reconnect that ends idle.
            fixture.snapshotValue = PlayerSnapshot()
            fixture.recordCommand()
            fixture.emit(PlayerEvent.TrackEnded(queueEmpty = true))
            runCurrent()
            fixture.eventsPort.setReconnecting(true)
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()
            fixture.eventsPort.setReconnecting(false)
            runCurrent()

            // When: the restarted idle delay has not elapsed yet.
            advanceTimeBy(9_999L)
            runCurrent()

            // Then: the old deadline is gone and only the fresh delay can leave.
            assertEquals(0, fixture.leaveCalls, "the pre-reconnect deadline must not fire")

            advanceTimeBy(2L)
            runCurrent()

            assertEquals(1, fixture.leaveCalls, "an idle reconnect must schedule one fresh leave delay")
        }

    @Test
    fun `Given our own reconnect is pending When play connects Then keep the engine and announce reconnecting`() =
        coordinatorTest { fixture ->
            // Given: a live track and a playback request while our reconnect owns the session.
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            fixture.eventsPort.connectOutcomeResult = PlayerVoiceConnectOutcome.RECONNECTING
            coEvery { fixture.engine.stop() } returns true
            fixture.recordCommand()

            // When: /play loads and tries to connect.
            fixture.startPlayback("track")
            advanceUntilIdle()

            // Then: no rollback runs and the accurate reconnecting hint is announced.
            coVerify(exactly = 0) { fixture.engine.stop() }
            assertEquals(
                listOf(english(PlayerMessageKeys.PLAYER_VOICE_SESSION_RECONNECTING)),
                fixture.sentTexts,
            )
            assertFalse(
                fixture.sentTexts.contains(english(PlayerMessageKeys.PLAYER_VOICE_SESSION_REFUSED)),
                "a pending reconnect must not be reported as a foreign refusal",
            )
            assertEquals(listOf(fixture.target), fixture.eventsPort.connected)
        }

    @Test
    fun `Given our own reconnect is pending When a content connect is refused Then do not roll back and announce reconnecting`() =
        coordinatorTest { fixture ->
            // Given: a live ghost track and a content command refused by our own pending reconnect.
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            fixture.eventsPort.connectOutcomeResult = PlayerVoiceConnectOutcome.RECONNECTING
            coEvery { fixture.engine.stop() } returns true
            fixture.recordCommand()

            // When: the content command loads and connects.
            fixture.coordinator.loadAndConnect(fixture.target) {}
            advanceUntilIdle()

            // Then: the live engine is preserved and the reconnecting hint is announced.
            coVerify(exactly = 0) { fixture.engine.stop() }
            assertEquals(
                listOf(english(PlayerMessageKeys.PLAYER_VOICE_SESSION_RECONNECTING)),
                fixture.sentTexts,
            )
        }

    @Test
    fun `Given a foreign refusal When a content connect is refused Then roll back once and announce refused`() =
        coordinatorTest { fixture ->
            // Given: a live ghost track and a foreign voice session refusing the connect.
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            fixture.eventsPort.connectOutcomeResult = PlayerVoiceConnectOutcome.REFUSED
            coEvery { fixture.engine.stop() } returns true
            fixture.recordCommand()

            // When: the content command loads and connects.
            fixture.coordinator.loadAndConnect(fixture.target) {}
            advanceUntilIdle()

            // Then: the ghost track is rolled back once and the foreign refusal is announced.
            coVerify(exactly = 1) { fixture.engine.stop() }
            assertEquals(
                listOf(english(PlayerMessageKeys.PLAYER_VOICE_SESSION_REFUSED)),
                fixture.sentTexts,
            )
        }

    @Test
    fun `Given the adapter is closing When a content connect is refused Then do not roll back or announce`() =
        coordinatorTest { fixture ->
            // Given: a live ghost track and a closing adapter refusing the connect.
            fixture.snapshotValue = PlayerSnapshot(current = track(), hasActiveTrack = true)
            fixture.playback.value = PlayerPlaybackState(revision = 1, activeTrack = true)
            fixture.eventsPort.connectOutcomeResult = PlayerVoiceConnectOutcome.CLOSING
            coEvery { fixture.engine.stop() } returns true
            fixture.recordCommand()

            // When: the content command loads and connects.
            fixture.coordinator.loadAndConnect(fixture.target) {}
            advanceUntilIdle()

            // Then: shutdown is silent and leaves the engine untouched.
            coVerify(exactly = 0) { fixture.engine.stop() }
            assertEquals(emptyList(), fixture.sentTexts)
            assertEquals(listOf(fixture.target), fixture.eventsPort.connected)
        }

    private fun coordinatorTest(block: suspend TestScope.(PlayerMessageCoordinatorFixture) -> Unit) = runTest {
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
        private val expected = GuildLocalizationService(
            getGuildLocaleUseCase = GetGuildLocaleUseCase(EmptyLocaleRepository()),
            catalog = LocalizationCatalog.load(),
        )
    }
}
