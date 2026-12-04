package es.wokis.player.engine

import com.github.topi314.lavasrc.spotify.SpotifySourceManager
import com.github.topi314.lavasrc.ytdlp.YtdlpAudioSourceManager
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import dev.lavalink.youtube.YoutubeAudioSourceManager
import dev.lavalink.youtube.cipher.RemoteCipherManager
import dev.lavalink.youtube.clients.MusicWithThumbnail
import dev.lavalink.youtube.clients.Tv
import dev.lavalink.youtube.clients.TvHtml5SimplyWithThumbnail
import dev.lavalink.youtube.clients.WebWithThumbnail
import es.wokis.player.engine.config.DeezerSourceConfig
import es.wokis.player.engine.config.InvidiousSourceConfig
import es.wokis.player.engine.config.KokoroSourceConfig
import es.wokis.player.engine.config.PlayerSourcesConfig
import es.wokis.player.engine.config.SpotifySourceConfig
import es.wokis.player.engine.config.TidalSourceConfig
import es.wokis.player.engine.config.YoutubeSourceConfig
import es.wokis.player.engine.source.FallbackSourceManager
import es.wokis.player.engine.source.LavaAudioPlayerManagers
import es.wokis.player.engine.source.YtdlpFallbackAudioSourceManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerSourceConfigurationTest {

    @Test
    fun `Given the default config When the source graph is built Then local and remote are available without optional providers`() {
        val manager = LavaAudioPlayerManagers.create(PlayerSourcesConfig())

        val sourceNames = manager.allSources().map { it.sourceName }

        try {
            assertTrue("local" in sourceNames)
            assertTrue("http" in sourceNames)
            assertFalse("youtube" in sourceNames)
            assertFalse("deezer" in sourceNames)
            assertFalse("spotify" in sourceNames)
            assertFalse("tidal" in sourceNames)
            assertFalse("kokoro" in sourceNames)
            assertFalse("invidious" in sourceNames)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given every optional provider enabled When the source graph is built Then each provider is registered`() {
        val manager = LavaAudioPlayerManagers.create(everyProviderSources())

        val sourceNames = manager.allSources().map { it.sourceName }

        try {
            assertTrue("youtube" in sourceNames)
            assertTrue("deezer" in sourceNames)
            assertTrue("spotify" in sourceNames)
            assertTrue("tidal" in sourceNames)
            assertTrue("kokoro" in sourceNames)
            assertTrue("invidious" in sourceNames)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given Invidious and YouTube enabled When the graph is built Then YouTube is tried before Invidious`() {
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(
                youtube = YoutubeSourceConfig(enabled = true),
                invidious = InvidiousSourceConfig(enabled = true, baseUrl = "https://inv.example"),
            ),
        )

        try {
            val coordinator = manager.sourceManagers.filterIsInstance<FallbackSourceManager>().single()
            assertEquals("youtube", coordinator.delegates[0].sourceName)
            assertEquals("youtube", coordinator.delegates[1].sourceName)
            assertEquals("invidious", coordinator.delegates[2].sourceName)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given Invidious enabled without a base URL When the graph is built Then it is not registered`() {
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(invidious = InvidiousSourceConfig(enabled = true)),
        )

        try {
            assertFalse("invidious" in manager.allSources().map { it.sourceName })
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube enabled When the source graph is built Then the client chain is TV, TV Simply, Web and Music in order`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true)),
        )

        try {
            // When
            val youtube = manager.allSources().filterIsInstance<YoutubeAudioSourceManager>().single()

            // Then
            assertNotNull(youtube.getClient(Tv::class.java))
            assertEquals(
                listOf(
                    Tv::class.java,
                    TvHtml5SimplyWithThumbnail::class.java,
                    WebWithThumbnail::class.java,
                    MusicWithThumbnail::class.java,
                ),
                youtube.clients.map { it.javaClass },
            )
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube enabled When the source graph is built Then the leading TV client is playback only and OAuth capable`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true)),
        )

        try {
            // When
            val youtube = manager.allSources().filterIsInstance<YoutubeAudioSourceManager>().single()
            val tv = assertNotNull(youtube.getClient(Tv::class.java))

            // Then
            // OAuth is what unlocks stream resolution; handling requests is left to the clients below,
            // so TV must never win metadata or search resolution.
            assertTrue(tv.supportsOAuth())
            assertFalse(tv.canHandleRequest(YOUTUBE_VIDEO_ID))
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube enabled When the source graph is built Then yt-dlp is registered once and right before the v2 provider`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true)),
        )

        try {
            // When
            val sources = manager.allSources()
            val ytdlp = sources.filterIsInstance<YtdlpAudioSourceManager>().single()
            val youtube = sources.filterIsInstance<YoutubeAudioSourceManager>().single()

            // Then
            // The registered provider must be the fall-through wrapper, not the raw yt-dlp
            // manager: the raw one rethrows a RuntimeException and aborts the chain before the
            // Tv OAuth client below ever gets the reference.
            assertIs<YtdlpFallbackAudioSourceManager>(ytdlp)
            assertEquals(sources.indexOf(ytdlp) + 1, sources.indexOf(youtube))
            // Both providers report the same source name, so `sourceNames` contains "youtube"
            // twice and a lookup by name resolves to yt-dlp. Registration order is the only thing
            // that keeps the v2 provider reachable, hence the class-based filters everywhere else.
            assertEquals("youtube", ytdlp.sourceName)
            assertEquals(ytdlp.sourceName, youtube.sourceName)
            assertEquals(2, sources.count { it.sourceName == "youtube" })
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube enabled When the source graph is built Then yt-dlp gets the pinned path, limits and args`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true)),
        )

        try {
            // When
            val ytdlp = manager.allSources().filterIsInstance<YtdlpAudioSourceManager>().single()

            // Then
            assertEquals("yt-dlp", ytdlp.path)
            assertEquals(10, ytdlp.searchLimit)
            assertEquals(25, ytdlp.mixPlaylistLoadLimit)
            assertEquals(1000, ytdlp.playlistLoadLimit)
            assertContentEquals(EXPECTED_YTDLP_ARGS, ytdlp.customLoadArgs)
            assertContentEquals(EXPECTED_YTDLP_ARGS, ytdlp.customPlaybackArgs)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given the yt-dlp provider When reading its search prefix Then it is the shared ytsearch prefix`() {
        // Both providers answer to the same prefix, so the registration order in LavaAudioPlayerManagers
        // is what makes the queue resolve searches through yt-dlp instead of the fragile clients.
        assertEquals("ytsearch:", YtdlpAudioSourceManager.SEARCH_PREFIX)
        assertEquals(YoutubeAudioSourceManager.SEARCH_PREFIX, YtdlpAudioSourceManager.SEARCH_PREFIX)
    }

    @Test
    fun `Given YouTube without OAuth When the source graph is built Then no refresh token is installed`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true)),
        )

        try {
            // When
            val youtube = manager.allSources().filterIsInstance<YoutubeAudioSourceManager>().single()

            // Then
            assertNotNull(youtube.getOauth2Handler())
            assertNull(youtube.getOauth2RefreshToken())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube with a blank OAuth token When the source graph is built Then no refresh token is installed`() {
        assertBlankTokenIsSkipped(oauth2Token = BLANK_OAUTH_TOKEN)
    }

    @Test
    fun `Given YouTube with a whitespace only OAuth token When the source graph is built Then no refresh token is installed`() {
        assertBlankTokenIsSkipped(oauth2Token = WHITESPACE_OAUTH_TOKEN)
    }

    @Test
    fun `Given YouTube with a blank OAuth token When the graph is built Then it does not throw and TV leads the OAuth clients`() {
        // Given / When
        // A blank token used to be forwarded to useOauth2 regardless, and because Tv was not in
        // the client chain the handler warned about OAuth without any OAuth-compatible client.
        val manager = assertDoesNotThrow {
            LavaAudioPlayerManagers.create(
                PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true, oauth2Token = BLANK_OAUTH_TOKEN)),
            )
        }

        try {
            // Then
            val youtube = manager.allSources().filterIsInstance<YoutubeAudioSourceManager>().single()
            val tv = assertNotNull(youtube.getClient(Tv::class.java))

            assertTrue(youtube.clients.first() is Tv)
            assertTrue(tv.supportsOAuth())
            assertNull(youtube.getOauth2RefreshToken())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given a remote cipher configured When the source graph is built Then the v2 provider keeps using it`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(
                youtube = YoutubeSourceConfig(
                    enabled = true,
                    remoteCipherUrl = "https://cipher.example/api",
                    remoteCipherPassword = "secret",
                ),
            ),
        )

        try {
            // When
            val youtube = manager.allSources().filterIsInstance<YoutubeAudioSourceManager>().single()

            // Then
            val remoteCipher = assertIs<RemoteCipherManager>(youtube.getRemoteCipherManager())
            assertEquals("https://cipher.example/api", remoteCipher.remoteUrl)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `Given YouTube disabled but every other provider enabled When the source graph is built Then yt-dlp is absent`() {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(
                deezer = DeezerSourceConfig(enabled = true, masterDecryptionKey = "key", arlToken = "token"),
                spotify = SpotifySourceConfig(enabled = true, clientId = "id", clientSecret = "secret"),
            ),
        )

        try {
            // When
            val sources = manager.allSources()

            // Then
            assertTrue(sources.none { it is YtdlpAudioSourceManager })
            assertTrue(sources.none { it is YoutubeAudioSourceManager })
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
            val spotify = manager.allSources().filterIsInstance<SpotifySourceManager>().single()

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
            val spotify = manager.allSources().filterIsInstance<SpotifySourceManager>().single()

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

    /**
     * A non-blank token would make the v2 provider refresh it against YouTube while the graph is
     * built, so the wiring is pinned through the skip path only: blank tokens must leave the handler
     * without a refresh token, which is what keeps an OAuth-less configuration offline.
     */
    private fun assertBlankTokenIsSkipped(oauth2Token: String) {
        // Given
        val manager = LavaAudioPlayerManagers.create(
            PlayerSourcesConfig(youtube = YoutubeSourceConfig(enabled = true, oauth2Token = oauth2Token)),
        )

        try {
            // When
            val youtube = manager.allSources().filterIsInstance<YoutubeAudioSourceManager>().single()

            // Then
            assertNotNull(youtube.getOauth2Handler())
            assertNull(youtube.getOauth2RefreshToken())
        } finally {
            manager.shutdown()
        }
    }

    /** Unwraps the coordinator so provider-level assertions keep working in either configuration. */
    private fun AudioPlayerManager.allSources(): List<AudioSourceManager> = sourceManagers.flatMap { source ->
        when (source) {
            is FallbackSourceManager -> source.delegates
            else -> listOf(source)
        }
    }

    private fun everyProviderSources(): PlayerSourcesConfig = PlayerSourcesConfig(
        youtube = YoutubeSourceConfig(enabled = true),
        deezer = DeezerSourceConfig(enabled = true, masterDecryptionKey = "key", arlToken = "token"),
        spotify = SpotifySourceConfig(enabled = true, clientId = "id", clientSecret = "secret"),
        tidal = TidalSourceConfig(enabled = true, countryCode = "ES", token = "token"),
        kokoro = KokoroSourceConfig(baseUrl = "http://localhost:8880"),
        invidious = InvidiousSourceConfig(enabled = true, baseUrl = "https://inv.example"),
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
        const val YOUTUBE_VIDEO_ID = "dQw4w9WgXcQ"
        const val BLANK_OAUTH_TOKEN = ""
        const val WHITESPACE_OAUTH_TOKEN = " \t\n "

        // Mirrors the pinned yt-dlp arguments in LavaAudioPlayerManagers: the same array is used for
        // load and playback. Only `visionos` is left: it is the single client that still resolves
        // playable streams without a PO token, so the pin must not drift back to a client list.
        val EXPECTED_YTDLP_ARGS = arrayOf(
            "-q",
            "--no-warnings",
            "-f",
            "bestaudio",
            "-J",
            "--extractor-args",
            "youtube:player_client=visionos",
        )
    }
}
