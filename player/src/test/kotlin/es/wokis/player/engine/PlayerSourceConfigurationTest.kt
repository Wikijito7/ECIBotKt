package es.wokis.player.engine

import com.github.topi314.lavasrc.spotify.SpotifySourceManager
import dev.lavalink.youtube.YoutubeAudioSourceManager
import dev.lavalink.youtube.clients.TvHtml5SimplyWithThumbnail
import es.wokis.player.engine.config.DeezerSourceConfig
import es.wokis.player.engine.config.KokoroSourceConfig
import es.wokis.player.engine.config.PlayerSourcesConfig
import es.wokis.player.engine.config.SpotifySourceConfig
import es.wokis.player.engine.config.TidalSourceConfig
import es.wokis.player.engine.config.YoutubeSourceConfig
import es.wokis.player.engine.source.LavaAudioPlayerManagers
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlayerSourceConfigurationTest {

    @Test
    fun `Given the default config When the source graph is built Then local and remote are available without optional providers`() {
        val manager = LavaAudioPlayerManagers.create(PlayerSourcesConfig())

        val sourceNames = manager.sourceManagers.map { it.sourceName }

        try {
            assertTrue("local" in sourceNames)
            assertTrue("http" in sourceNames)
            assertFalse("youtube" in sourceNames)
            assertFalse("deezer" in sourceNames)
            assertFalse("spotify" in sourceNames)
            assertFalse("tidal" in sourceNames)
            assertFalse("kokoro" in sourceNames)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given every optional provider enabled When the source graph is built Then each provider is registered`() {
        val manager = LavaAudioPlayerManagers.create(everyProviderSources())

        val sourceNames = manager.sourceManagers.map { it.sourceName }

        try {
            assertTrue("youtube" in sourceNames)
            assertTrue("deezer" in sourceNames)
            assertTrue("spotify" in sourceNames)
            assertTrue("tidal" in sourceNames)
            assertTrue("kokoro" in sourceNames)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube enabled When the source graph is built Then the TV client is TvHtml5SimplyWithThumbnail`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true)),
        )

        try {
            // When
            val youtube = manager.sourceManagers.filterIsInstance<YoutubeAudioSourceManager>().single()

            // Then
            assertNotNull(youtube.getClient(TvHtml5SimplyWithThumbnail::class.java))
            assertIs<TvHtml5SimplyWithThumbnail>(youtube.clients.first())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given Spotify with a custom endpoint When the source graph is built Then the partner API is preferred`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(
                spotify = SpotifySourceConfig(
                    enabled = true,
                    clientId = "id",
                    clientSecret = "secret",
                    customEndpoint = "https://spotify.example/api/token",
                ),
            ),
        )

        try {
            // When
            val spotify = manager.sourceManagers.filterIsInstance<SpotifySourceManager>().single()

            // Then
            assertTrue(spotify.prefersPartnerApi())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given Spotify without a custom endpoint When the source graph is built Then the partner API is not preferred`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(
                spotify = SpotifySourceConfig(enabled = true, clientId = "id", clientSecret = "secret"),
            ),
        )

        try {
            // When
            val spotify = manager.sourceManagers.filterIsInstance<SpotifySourceManager>().single()

            // Then
            assertFalse(spotify.prefersPartnerApi())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given a default config When an engine is created Then it owns an empty engine that can close`() {
        val engine = PlayerEngines.fromConfig(PlayerSourcesConfig())

        try {
            assertTrue(engine.isQueueEmpty())
            assertTrue(engine.snapshot().queue.isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun `Given every provider enabled When a shared factory creates an engine Then the new libraries wire without missing APIs`() {
        // Given
        val factory = PlayerEngines.factory(everyProviderSources())

        try {
            // When
            val engine = factory.create()

            try {
                // Then
                assertTrue(engine.isQueueEmpty())
                assertTrue(engine.snapshot().queue.isEmpty())
            } finally {
                engine.close()
            }
        } finally {
            factory.close()
        }
    }

    private fun everyProviderSources(): PlayerSourcesConfig = PlayerSourcesConfig(
        youtube = YoutubeSourceConfig(enabled = true),
        deezer = DeezerSourceConfig(enabled = true, masterDecryptionKey = "key", arlToken = "token"),
        spotify = SpotifySourceConfig(enabled = true, clientId = "id", clientSecret = "secret"),
        tidal = TidalSourceConfig(enabled = true, countryCode = "ES", token = "token"),
        kokoro = KokoroSourceConfig(baseUrl = "http://localhost:8880"),
    )

    /**
     * Lavasrc 4.8.3 exposes `setPreferPartnerApi` without a getter, so the wiring is pinned through
     * the field the setter mutates.
     */
    private fun SpotifySourceManager.prefersPartnerApi(): Boolean =
        SpotifySourceManager::class.java
            .getDeclaredField(PREFER_PARTNER_API_FIELD)
            .apply { isAccessible = true }
            .getBoolean(this)

    private companion object {
        const val PREFER_PARTNER_API_FIELD = "preferPartnerApi"
    }
}
