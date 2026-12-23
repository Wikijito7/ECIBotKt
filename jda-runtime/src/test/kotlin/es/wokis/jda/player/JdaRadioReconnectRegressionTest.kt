package es.wokis.jda.player

import es.wokis.commands.player.PlayerVoiceTarget
import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.ChannelId
import es.wokis.domain.model.GuildId
import es.wokis.jda.voice.JdaAudioSendHandler
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.model.PlayerTrack
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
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
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import net.dv8tion.jda.api.managers.AudioManager
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Radio-specific regression for the radio-stop -> reconnect flow: a radio stream ending must not
 * leave a stale leave timer or let reconnect wipe the queue; after the reconnect the next
 * `/radio play` must start on the preserved session and queue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JdaRadioReconnectRegressionTest {

    @Test
    fun `Given a radio ended with an armed leave When reconnect runs Then keep the session and start the next radio`() =
        runTest {
            val fixture = RadioRuntimeFixture(testScheduler)
            try {
                // Given: a radio stream is playing through the coordinator's load-then-connect flow.
                val coordinator = fixture.runtime.messagesFor(fixture.guild)
                runCurrent()
                coordinator.loadAndConnect(fixture.target) {
                    fixture.engine.playRadio("Jungle Radio", RADIO_ONE_URL, FAVICON)
                }
                advanceUntilIdle()
                assertEquals("Jungle Radio", fixture.engine.snapshot().current?.displayName)
                assertTrue(fixture.connected, "the radio play must open a voice session")
                assertEquals(1, fixture.openCount)

                // And: the radio stream ends idle, arming the 10s leave timer.
                fixture.engine.finishRadio()
                runCurrent()
                advanceTimeBy(1_000L)
                runCurrent()

                // When: the bot reconnects before that stale deadline.
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())
                assertTrue(fixture.connected, "the reconnect must keep a live voice session")
                assertNotNull(fixture.installedHandler, "the reconnect must install a fresh pipeline")
                val afterReconnectHandler = fixture.installedHandler as JdaAudioSendHandler
                assertTrue(afterReconnectHandler.canProvide(), "the reconnected pipeline must send audio")
                assertEquals(0, fixture.engine.stopCalls, "reconnect must not stop the engine")

                // When: the next /radio play starts on the reconnected session.
                coordinator.loadAndConnect(fixture.target) {
                    fixture.engine.playRadio("Next Radio", RADIO_TWO_URL, FAVICON)
                }
                advanceUntilIdle()

                // Then: the next radio plays and no stale leave stops the engine afterwards.
                assertEquals(listOf("Jungle Radio", "Next Radio"), fixture.engine.playedRadios)
                assertEquals("Next Radio", fixture.engine.snapshot().current?.displayName)
                assertTrue(fixture.connected)
                assertEquals(0, fixture.engine.stopCalls)
                assertEquals(2, fixture.openCount, "the next radio reuses the reconnected same-channel session")
                val live = fixture.installedHandler as JdaAudioSendHandler
                assertTrue(live.canProvide(), "the next radio must have a live pipeline")

                advanceTimeBy(10_001L)
                runCurrent()
                assertEquals(0, fixture.engine.stopCalls, "a stale radio leave must not stop the active radio")
                assertTrue(fixture.connected)
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `Given a radio ended with queued tracks When reconnect runs Then preserve the queue and start the next radio`() =
        runTest {
            val fixture = RadioRuntimeFixture(testScheduler)
            try {
                // Given: a playing radio and a queued track.
                val coordinator = fixture.runtime.messagesFor(fixture.guild)
                runCurrent()
                coordinator.loadAndConnect(fixture.target) {
                    fixture.engine.playRadio("Jungle Radio", RADIO_ONE_URL, FAVICON)
                }
                advanceUntilIdle()
                val queued = PlayerTrack(identifier = "queued", title = "Queued", author = "Artist")
                fixture.engine.finishRadio(queueAfter = listOf(queued))
                runCurrent()

                // When: the radio ends and the bot reconnects.
                val queueBeforeReconnect = fixture.engine.snapshot().queue
                assertEquals(listOf(queued), queueBeforeReconnect)
                val reconnect = async { fixture.runtime.reconnect(fixture.guild, fixture.channel) }
                runCurrent()
                assertEquals(JdaPlayerReconnectResult.Reconnected, reconnect.await())

                // Then: the queue survives the reconnect untouched and the engine was never stopped.
                assertEquals(queueBeforeReconnect, fixture.engine.snapshot().queue, "the queue must survive reconnect")
                assertEquals(0, fixture.engine.stopCalls)

                // When: the next /radio play starts.
                coordinator.loadAndConnect(fixture.target) {
                    fixture.engine.playRadio("Next Radio", RADIO_TWO_URL, FAVICON)
                }
                advanceUntilIdle()

                // Then: the next radio plays while the queued track is still preserved.
                assertEquals(listOf("Jungle Radio", "Next Radio"), fixture.engine.playedRadios)
                assertEquals("Next Radio", fixture.engine.snapshot().current?.displayName)
                assertEquals(listOf(queued), fixture.engine.snapshot().queue)
                assertTrue(fixture.connected)
                assertEquals(0, fixture.engine.stopCalls)
            } finally {
                fixture.close()
            }
        }

    private class RadioRuntimeFixture(scheduler: TestCoroutineScheduler) : AutoCloseable {

        val audioManager: AudioManager = mockk()
        val jda: JDA = mockk()
        val channel: VoiceChannel = mockk {
            every { idLong } returns VOICE_CHANNEL_ID
            every { name } returns "General"
        }
        val guild: Guild = mockk {
            every { idLong } returns GUILD_ID
            every { name } returns "Jungle"
            every { audioManager } returns this@RadioRuntimeFixture.audioManager
            every { jda } returns this@RadioRuntimeFixture.jda
            every { getVoiceChannelById(VOICE_CHANNEL_ID) } returns channel
        }
        val target = PlayerVoiceTarget(
            channelId = ChannelId(VOICE_CHANNEL_ID.toULong()),
            channelName = "General",
        )
        val engine = RecordingVoiceTestEngine()
        private val factory: PlayerEngineFactory = mockk {
            every { create() } returns engine
            justRun { close() }
        }
        private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        val runtime = JdaPlayerRuntime(
            scope = scope,
            serialDispatcherFactory = { UnconfinedTestDispatcher(scheduler) },
            localizationService = GuildLocalizationService(
                getGuildLocaleUseCase = GetGuildLocaleUseCase(EmptyLocaleRepository()),
                catalog = LocalizationCatalog.load(),
            ),
        )

        var connected = false
            private set
        var openCount = 0
            private set
        var installedHandler: AudioSendHandler? = null
            private set

        private val handlerSlot = slot<AudioSendHandler>()

        init {
            mockkObject(PlayerEngines)
            every { PlayerEngines.factory(any()) } returns factory
            every { jda.getVoiceChannelById(VOICE_CHANNEL_ID) } returns channel
            every { audioManager.setSendingHandler(capture(handlerSlot)) } answers {
                installedHandler = handlerSlot.captured
            }
            every { audioManager.setSendingHandler(null) } answers { installedHandler = null }
            every { audioManager.isConnected } answers { connected }
            every { audioManager.connectionStatus } answers {
                if (connected) ConnectionStatus.CONNECTED else ConnectionStatus.NOT_CONNECTED
            }
            every { audioManager.openAudioConnection(channel) } answers {
                openCount += 1
                connected = true
            }
            every { audioManager.closeAudioConnection() } answers { connected = false }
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
        private const val RADIO_ONE_URL = "https://radio.example/one"
        private const val RADIO_TWO_URL = "https://radio.example/two"
        private const val FAVICON = "https://radio.example/favicon.png"
    }
}
