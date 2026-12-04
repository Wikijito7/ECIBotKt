package services.lavaplayer

import es.wokis.services.config.ConfigService
import es.wokis.services.lavaplayer.AudioPlayerManagerProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioPlayerManagerProviderTest {

    private val configService = mockk<ConfigService>()
    private val audioPlayerManagerProvider = AudioPlayerManagerProvider(configService)

    @Test
    fun `When createPlayerEngine is called Then return a neutral player engine with empty state`() {
        // Given
        every { configService.config.youtube.oauth2Token } returns null
        every { configService.config.deezer.enabled } returns true
        every { configService.config.deezer.masterDecryptionKey } returns "master_key"
        every { configService.config.deezer.arlToken } returns "altoke"
        every { configService.config.spotify.enabled } returns true
        every { configService.config.spotify.clientId } returns "client_id"
        every { configService.config.spotify.clientSecret } returns "client_secret"
        every { configService.config.spotify.customEndpoint } returns ""
        every { configService.config.tidal.enabled } returns true
        every { configService.config.tidal.countryCode } returns "ES"
        every { configService.config.tidal.token } returns "altoke"
        every { configService.config.youtube.enabled } returns true
        every { configService.config.youtube.poToken } returns null
        every { configService.config.youtube.visitorData } returns null
        every { configService.config.youtube.remoteCipherUrl } returns null
        every { configService.config.youtube.remoteCipherPassword } returns null
        every { configService.config.kokoro.baseUrl } returns ""
        every { configService.config.kokoro.defaultVoice } returns ""
        every { configService.config.kokoro.defaultSpeed } returns 1.0f
        every { configService.config.kokoro.defaultLangCode } returns ""
        every { configService.config.invidious.enabled } returns false
        every { configService.config.invidious.baseUrl } returns ""
        every { configService.config.invidious.token } returns ""
        every { configService.config.invidious.useInvidiousProxy } returns true

        // When
        val actual = audioPlayerManagerProvider.createPlayerEngine()

        // Then
        try {
            assertTrue(actual.isQueueEmpty())
            assertNull(actual.snapshot().current)
        } finally {
            actual.close()
        }
    }
}
