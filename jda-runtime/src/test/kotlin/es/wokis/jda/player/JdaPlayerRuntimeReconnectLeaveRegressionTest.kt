package es.wokis.jda.player

import es.wokis.commands.player.PlayerVoiceTarget
import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.GuildId
import es.wokis.jda.voice.JdaAudioSendHandler
import es.wokis.jda.voice.JdaSelfVoiceStateListener
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import es.wokis.localization.PlayerMessageKeys
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.event.PlayerEvent
import es.wokis.player.engine.model.PlayerSnapshot
import es.wokis.player.engine.model.PlayerTrack
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.audio.AudioSendHandler
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.SelfUser
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent
import net.dv8tion.jda.api.managers.AudioManager
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Test
import java.util.function.Consumer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Regression coverage for the radio-end reconnect zombie at the runtime boundary:
 *
 * - the armed idle-leave timer must not stop the engine while a reconnect is pending or during its
 *   grace token;
 * - a late gateway self leave after the 2s grace is ignored while the owned session stays live
 *   through the whole bounded recheck budget (the audio manager reports connected or connecting),
 *   preserving the queue and fresh pipeline;
 * - a genuine external kick arrives with the audio manager still reporting live (JDA 6.7.0 detaches
 *   the audio session on voice-socket close, unordered against the gateway event) and drops during
 *   the poll window; the poll that sees it gone stops the engine and drops the adapter's ownership,
 *   regardless of the left channel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JdaPlayerRuntimeReconnectLeaveRegressionTest {

    @Test
    fun `Given an armed idle leave and a pending reconnect When the leave deadline passes Then keep the engine and session`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                fixture.engine.setState(PlayerSnapshot())
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val coordinator = fixture.runtime.messagesFor(fixture.guild)
                coordinator.recordCommand(
                    channelId = ChannelId(COMMAND_CHANNEL_ID.toULong()),
                    guildId = GuildId(GUILD_ID.toULong()),
                    guildLocale = null,
                    channelName = "General",
                )
                runCurrent()

                // Given: an idle radio-end arms the 10s leave timer, then reconnect starts at 9s.
                fixture.engine.emit(PlayerEvent.TrackEnded(queueEmpty = true))
                runCurrent()
                advanceTimeBy(9_000L)
                runCurrent()
                fixture.holdClose = true
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
                assertTrue(adapter.isReconnecting, "the fixture must have a reconnect pending")

                // When: the original leave deadline (t=10s) passes while the reconnect is pending.
                advanceTimeBy(1_001L)
                runCurrent()

                // Then: the stale leave must not stop the engine or close the session.
                assertEquals(0, fixture.engine.stopCalls, "the armed idle leave must not stop the engine")
                assertTrue(fixture.connected, "the voice session must remain live")
                assertTrue(adapter.isReconnecting, "the pending reconnect must keep its token")

                // And: confirming the close completes the reconnect with a fresh live session.
                fixture.confirmDisconnected()
                advanceTimeBy(50L)
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                assertEquals(0, fixture.engine.stopCalls)
                assertTrue(fixture.connected, "the reconnected session must be live")
                assertEquals(2, fixture.openCount)
                assertNotNull(fixture.installedHandler, "the reconnect must install its fresh pipeline")
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given a reconnect grace token When the idle leave expires during the grace Then keep the fresh session`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                fixture.engine.setState(PlayerSnapshot())
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val coordinator = fixture.runtime.messagesFor(fixture.guild)
                coordinator.recordCommand(
                    channelId = ChannelId(COMMAND_CHANNEL_ID.toULong()),
                    guildId = GuildId(GUILD_ID.toULong()),
                    guildLocale = null,
                    channelName = "General",
                )
                runCurrent()

                // Given: the idle leave is armed at t=0 and a reconnect completes at t=8.5s.
                fixture.engine.emit(PlayerEvent.TrackEnded(queueEmpty = true))
                runCurrent()
                advanceTimeBy(8_500L)
                runCurrent()
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
                assertTrue(adapter.isReconnecting, "the completed reconnect must hold its 2s grace token")
                val fresh = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler

                // When: the original leave deadline (t=10s) expires inside that grace.
                advanceTimeBy(1_501L)
                runCurrent()

                // Then: the grace token still suppresses the leave and keeps the fresh session.
                assertEquals(0, fixture.engine.stopCalls, "the grace token must suppress the idle leave")
                assertTrue(fixture.connected)
                assertSame(fresh, fixture.installedHandler, "the fresh pipeline must stay installed")
                assertTrue(adapter.isReconnecting, "the grace token is still alive at t=10s")
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given an expired reconnect grace and a live owned session When a late self leave arrives Then ignore it and preserve the queue`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                val queued = PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")
                fixture.engine.setState(
                    PlayerSnapshot(
                        current = PlayerTrack(identifier = "radio", title = "Radio", author = "Radio"),
                        queue = listOf(queued),
                        hasActiveTrack = true,
                    ),
                )
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
                assertTrue(adapter.isReconnecting, "the completed reconnect must hold its grace token")
                val fresh = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
                assertTrue(fresh.canProvide(), "the reconnect must install a live pipeline")
                val queueBeforeLeave = fixture.engine.snapshot().queue
                assertTrue(queueBeforeLeave.isNotEmpty(), "the fixture must keep a queue to preserve")

                // When: the 2s grace expires and the stale gateway self leave arrives afterwards.
                advanceTimeBy(2_001L)
                runCurrent()
                assertFalse(adapter.isReconnecting, "the grace token must expire at its documented bound")
                assertTrue(
                    adapter.hasLiveOwnedSession,
                    "the fresh owned session must still be reported live by the audio manager",
                )
                clearMocks(fixture.audioManager, answers = false)
                fixture.listener.onGuildVoiceUpdate(fixture.selfLeaveEvent(leftChannelId = VOICE_CHANNEL_ID))
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "no decision may run before the first poll")
                // When: the whole recheck budget passes with the fresh session still live.
                advanceTimeBy(RECHECK_BUDGET_MILLIS + 1L)
                runCurrent()

                // Then: the polls still saw a live owned session, so the stale leave is ignored.
                assertEquals(0, fixture.engine.stopCalls, "the late self leave must not stop the engine")
                assertEquals(queueBeforeLeave, fixture.engine.snapshot().queue, "the queue must be preserved")
                assertTrue(fixture.connected, "the fresh session must stay connected")
                assertSame(fresh, fixture.installedHandler, "the fresh pipeline must stay installed")
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given expired reconnect grace with live owned session When late self leave has no left channel Then ignore it without a crash`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                val queued = PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")
                fixture.engine.setState(
                    PlayerSnapshot(
                        current = PlayerTrack(identifier = "radio", title = "Radio", author = "Radio"),
                        queue = listOf(queued),
                        hasActiveTrack = true,
                    ),
                )
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
                val fresh = requireNotNull(fixture.installedHandler) as JdaAudioSendHandler
                val queueBeforeLeave = fixture.engine.snapshot().queue

                advanceTimeBy(2_001L)
                runCurrent()
                assertFalse(adapter.isReconnecting, "the grace token must expire at its documented bound")
                clearMocks(fixture.audioManager, answers = false)
                fixture.listener.onGuildVoiceUpdate(fixture.selfLeaveEvent(leftChannelId = null))
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "no decision may run before the first poll")
                advanceTimeBy(RECHECK_BUDGET_MILLIS + 1L)
                runCurrent()

                // Then: every poll still saw a live owned session, and the missing left channel changes nothing.
                assertEquals(0, fixture.engine.stopCalls, "a null left channel must not stop the engine")
                assertEquals(queueBeforeLeave, fixture.engine.snapshot().queue, "the queue must be preserved")
                assertTrue(fixture.connected, "the fresh session must stay connected")
                assertSame(fresh, fixture.installedHandler, "the fresh pipeline must stay installed")
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given expired reconnect grace When a genuine kick drops during the poll window Then stop the engine`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                fixture.engine.setState(
                    PlayerSnapshot(
                        current = PlayerTrack(identifier = "radio", title = "Radio", author = "Radio"),
                        queue = listOf(PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")),
                        hasActiveTrack = true,
                    ),
                )
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
                advanceTimeBy(2_001L)
                runCurrent()

                // When: JDA 6.7.0 reports the kick from another channel while still connected, because
                // the audio session detaches only when the voice socket closes.
                assertTrue(fixture.connected, "a genuine kick still reports connected at event dispatch")
                assertTrue(
                    adapter.hasLiveOwnedSession,
                    "the fixture must model a kick that still looks live at dispatch",
                )
                clearMocks(fixture.audioManager, answers = false)
                fixture.listener.onGuildVoiceUpdate(fixture.selfLeaveEvent(leftChannelId = OTHER_CHANNEL_ID))
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "the poll window must not stop before any check")

                // And: the first poll still sees the session live, then JDA drops it during the window.
                advanceTimeBy(RECHECK_POLL_MILLIS)
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "a live poll must not stop the engine")
                fixture.dropAudioSessionDuringDefer()
                advanceTimeBy(RECHECK_BUDGET_MILLIS)
                runCurrent()
                advanceUntilIdle()

                // Then: a poll saw no live session, so it is a genuine external leave and stops the engine.
                assertEquals(1, fixture.engine.stopCalls, "an external kick must stop the engine")
                assertEquals(PlayerSnapshot(), fixture.engine.snapshot(), "an external kick clears the queue")
                assertFalse(fixture.connected, "an external kick leaves the session disconnected")
                // JDA already dropped the session, so the disconnect must not close it twice.
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
                fixture.markConnected()
                assertFalse(
                    adapter.hasLiveOwnedSession,
                    "the external leave must disconnect and drop ownership of the session",
                )
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given no reconnect When a genuine kick drops during the poll window Then stop the engine and clear the queue`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                fixture.engine.setState(
                    PlayerSnapshot(
                        current = PlayerTrack(identifier = "radio", title = "Radio", author = "Radio"),
                        queue = listOf(PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")),
                        hasActiveTrack = true,
                    ),
                )
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)

                // When: JDA 6.7.0 reports the external kick while still connected, and drops the
                // audio session during the poll window.
                assertTrue(fixture.connected, "a genuine kick still reports connected at event dispatch")
                fixture.listener.onGuildVoiceUpdate(fixture.selfLeaveEvent(leftChannelId = VOICE_CHANNEL_ID))
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "the poll window must not stop before any check")
                advanceTimeBy(RECHECK_POLL_MILLIS)
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "a live poll must not stop the engine")
                fixture.dropAudioSessionDuringDefer()
                advanceTimeBy(RECHECK_BUDGET_MILLIS)
                runCurrent()
                advanceUntilIdle()

                // Then: a poll saw no live session, so the genuine leave stops the engine and drops
                // ownership without closing twice.
                assertEquals(1, fixture.engine.stopCalls)
                assertEquals(PlayerSnapshot(), fixture.engine.snapshot())
                assertFalse(fixture.connected)
                verify(exactly = 0) { fixture.audioManager.closeAudioConnection() }
                fixture.markConnected()
                assertFalse(
                    adapter.hasLiveOwnedSession,
                    "the external kick must disconnect and drop ownership of the session",
                )
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given our own reconnect is pending When play tries to connect Then preserve the engine and announce localized reconnecting`() =
        runTest {
            val fixture = RuntimeLeaveFixture(testScheduler)
            try {
                // Given: a live engine and a reconnect that closed the old pipeline but awaits JDA.
                val active = PlayerTrack(identifier = "track", title = "Song", author = "Artist")
                val queued = PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")
                fixture.engine.setState(
                    PlayerSnapshot(current = active, queue = listOf(queued), hasActiveTrack = true),
                )
                assertTrue(fixture.runtime.connect(fixture.guild, fixture.channel))
                val coordinator = fixture.runtime.messagesFor(fixture.guild)
                coordinator.recordCommand(
                    channelId = ChannelId(COMMAND_CHANNEL_ID.toULong()),
                    guildId = GuildId(GUILD_ID.toULong()),
                    guildLocale = null,
                    channelName = "General",
                )
                runCurrent()
                fixture.holdClose = true
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                val adapter = fixture.runtime.voiceAdapterFor(fixture.guild)
                assertTrue(adapter.isReconnecting)
                val stateBefore = fixture.engine.snapshot()

                // When: /play loads a live presentation and connects during the pending reconnect.
                coordinator.loadAndConnect(
                    PlayerVoiceTarget(ChannelId(VOICE_CHANNEL_ID.toULong()), "General"),
                ) {
                    fixture.engine.emit(PlayerEvent.QueueChanged(stateBefore))
                }
                runCurrent()

                // Then: no rollback stops the engine and the localized reconnecting hint is sent.
                assertEquals(0, fixture.engine.stopCalls, "a pending reconnect must not roll back the engine")
                assertEquals(stateBefore, fixture.engine.snapshot(), "the queue must be preserved")
                assertEquals(
                    listOf(fixture.localization.getDefaultString(PlayerMessageKeys.PLAYER_VOICE_SESSION_RECONNECTING)),
                    fixture.sentTexts,
                )
                assertFalse(
                    fixture.sentTexts.contains(
                        fixture.localization.getDefaultString(PlayerMessageKeys.PLAYER_VOICE_SESSION_REFUSED)
                    ),
                    "our own reconnect must not be reported as a foreign refusal"
                )
                assertTrue(adapter.isReconnecting, "the refused play must leave the reconnect pending")

                // And: confirming the close still completes the reconnect with the queue intact.
                fixture.confirmDisconnected()
                advanceTimeBy(50L)
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                assertEquals(0, fixture.engine.stopCalls)
                assertEquals(stateBefore, fixture.engine.snapshot())
                assertTrue(fixture.connected)
            } finally {
                fixture.close()
            }
        }

    private class RuntimeLeaveFixture(scheduler: TestCoroutineScheduler) : AutoCloseable {

        val audioManager: AudioManager = mockk()
        val jda: JDA = mockk()
        val channel: VoiceChannel = mockk {
            every { idLong } returns VOICE_CHANNEL_ID
            every { name } returns "General"
        }
        val guild: Guild = mockk {
            every { idLong } returns GUILD_ID
            every { name } returns "Jungle"
            every { audioManager } returns this@RuntimeLeaveFixture.audioManager
            every { jda } returns this@RuntimeLeaveFixture.jda
            every { getVoiceChannelById(VOICE_CHANNEL_ID) } returns channel
        }
        val engine = RecordingVoiceTestEngine()
        private val factory: PlayerEngineFactory = mockk {
            every { create() } returns engine
            justRun { close() }
        }
        val localization = GuildLocalizationService(
            getGuildLocaleUseCase = GetGuildLocaleUseCase(EmptyLocaleRepository()),
            catalog = LocalizationCatalog.load(),
        )
        private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        val runtime = JdaPlayerRuntime(
            scope = scope,
            serialDispatcherFactory = { UnconfinedTestDispatcher(scheduler) },
            localizationService = localization,
        )
        val listener = JdaSelfVoiceStateListener(runtime)
        val sentTexts = mutableListOf<String>()

        private val commandMessage = mockk<Message> {
            every { idLong } returns COMMAND_MESSAGE_ID
        }
        private val createAction = mockk<MessageCreateAction> {
            every { queue(any(), any()) } answers {
                firstArg<Consumer<Message>>().accept(commandMessage)
            }
        }
        private val commandChannel: TextChannel = mockk {
            every { idLong } returns COMMAND_CHANNEL_ID
            every { isObfuscated } returns false
            every { sendMessage(any<String>()) } answers {
                sentTexts += firstArg<String>()
                createAction
            }
            every { sendMessage(any<MessageCreateData>()) } returns createAction
        }

        private var audioConnected = false
        private var audioStatus = ConnectionStatus.NOT_CONNECTED
        val connected: Boolean
            get() = audioConnected
        var holdClose = false
        var openCount = 0
            private set
        var installedHandler: AudioSendHandler? = null
            private set

        private val handlerSlot = slot<AudioSendHandler>()

        init {
            mockkObject(PlayerEngines)
            every { PlayerEngines.factory(any()) } returns factory
            every { jda.getVoiceChannelById(VOICE_CHANNEL_ID) } returns channel
            every { jda.getTextChannelById(COMMAND_CHANNEL_ID) } returns commandChannel
            every { audioManager.setSendingHandler(capture(handlerSlot)) } answers {
                installedHandler = handlerSlot.captured
            }
            every { audioManager.setSendingHandler(null) } answers { installedHandler = null }
            every { audioManager.isConnected } answers { audioConnected }
            every { audioManager.connectionStatus } answers { audioStatus }
            every { audioManager.openAudioConnection(channel) } answers {
                openCount += 1
                audioConnected = true
                audioStatus = ConnectionStatus.CONNECTED
            }
            every { audioManager.closeAudioConnection() } answers {
                if (!holdClose) {
                    audioConnected = false
                    audioStatus = ConnectionStatus.NOT_CONNECTED
                }
            }
        }

        /**
         * Models JDA 6.7.0 detaching the audio session on voice-socket close, unordered against the
         * gateway event: callers dispatch the kick while still connected, then use this during the
         * poll window so the next check observes the session gone.
         */
        fun dropAudioSessionDuringDefer() {
            audioConnected = false
            audioStatus = ConnectionStatus.NOT_CONNECTED
        }

        fun markConnected() {
            audioConnected = true
            audioStatus = ConnectionStatus.CONNECTED
        }

        fun confirmDisconnected() {
            holdClose = false
            audioConnected = false
            audioStatus = ConnectionStatus.NOT_CONNECTED
        }

        fun selfLeaveEvent(leftChannelId: Long?): GuildVoiceUpdateEvent {
            val selfUser: SelfUser = mockk { every { idLong } returns SELF_USER_ID }
            every { jda.selfUser } returns selfUser
            val member: Member = mockk { every { idLong } returns SELF_USER_ID }
            val leftChannel: AudioChannelUnion? = leftChannelId?.let { channelId ->
                mockk { every { idLong } returns channelId }
            }
            val event: GuildVoiceUpdateEvent = mockk()
            every { event.member } returns member
            every { event.jda } returns jda
            every { event.channelJoined } returns null
            every { event.channelLeft } returns leftChannel
            every { event.guild } returns guild
            return event
        }

        override fun close() {
            scope.cancel()
            unmockkObject(PlayerEngines)
        }
    }

    private class EmptyLocaleRepository : LocaleRepository {

        override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = null

        override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
            error("the runtime must not persist a guild locale")

        override suspend fun removeGuildLocale(guildId: GuildId) =
            error("the runtime must not persist a guild locale")

        override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
    }

    private companion object {
        private const val GUILD_ID = 42L
        private const val VOICE_CHANNEL_ID = 45L
        private const val OTHER_CHANNEL_ID = 99L
        private const val COMMAND_CHANNEL_ID = 43L
        private const val COMMAND_MESSAGE_ID = 900L
        private const val SELF_USER_ID = 100L

        /** Mirrors the runtime poll step inside its bounded recheck budget (~3 checks, ~300ms). */
        private const val RECHECK_POLL_MILLIS = 100L
        private const val RECHECK_BUDGET_MILLIS = 300L
    }
}
