package es.wokis.player.engine.source

import com.github.topi314.lavasrc.deezer.DeezerAudioSourceManager
import com.github.topi314.lavasrc.mirror.DefaultMirroringAudioTrackResolver
import com.github.topi314.lavasrc.mirror.MirroringAudioSourceManager
import com.github.topi314.lavasrc.spotify.SpotifySourceManager
import com.github.topi314.lavasrc.tidal.TidalSourceManager
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers
import dev.lavalink.youtube.YoutubeAudioSourceManager
import dev.lavalink.youtube.YoutubeSourceOptions
import dev.lavalink.youtube.clients.MusicWithThumbnail
import dev.lavalink.youtube.clients.Tv
import dev.lavalink.youtube.clients.TvHtml5SimplyWithThumbnail
import dev.lavalink.youtube.clients.Web
import dev.lavalink.youtube.clients.WebWithThumbnail
import es.wokis.player.engine.config.InvidiousSourceConfig
import es.wokis.player.engine.config.PlayerSourcesConfig
import org.apache.http.impl.client.HttpClientBuilder
import org.slf4j.LoggerFactory
import com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager as DeprecatedYoutubeAudioSourceManager

/**
 * Builds the same Lavaplayer source-provider graph the Kord production runtime used.
 *
 * YouTube, Deezer, Spotify, Tidal, Kokoro TTS, local files and the generic remote fallback are
 * registered from the shared [PlayerSourcesConfig]. An optional Invidious source is registered
 * first so it claims YouTube URLs before the direct provider, and the yt-dlp subprocess provider
 * follows as an escape hatch for the failing YouTube clients. The deprecated YouTube source stays
 * excluded from the remote fallback to avoid clashing with the v2 provider.
 *
 * yt-dlp needs the `yt-dlp` binary and a Deno/Node runtime (used to solve the YouTube JavaScript
 * challenges) available inside the runtime image.
 */
internal object LavaAudioPlayerManagers {

    private val LOG = LoggerFactory.getLogger(LavaAudioPlayerManagers::class.java)

    // Hardcoded parity with the yt-dlp server test: no new configuration keys are introduced.
    private const val YTDLP_PATH = "yt-dlp"
    private const val YTDLP_SEARCH_LIMIT = 10
    private const val YTDLP_MIX_PLAYLIST_LOAD_LIMIT = 25
    private const val YTDLP_PLAYLIST_LOAD_LIMIT = 1000

    /**
     * `visionos` only: it serves the whole file, accepts unranged requests, needs no GVS PO token
     * and reports `REQUIRE_JS_PLAYER = False`. The TVHTML5 clients (`tv_samsung`, `web_embedded`)
     * hand out URLs bound to the yt-dlp user agent, which the Java HTTP stack does not send, so
     * playback ends in a 403.
     */
    private const val YTDLP_EXTRACTOR_ARGS = "youtube:player_client=visionos"

    // yt-dlp needs the format selected at load time so the returned JSON already contains a
    // resolved stream URL; the same arg set is also required for playback URL resolution.
    private val YTDLP_ARGS = arrayOf(
        "-q",
        "--no-warnings",
        "-f",
        "bestaudio",
        "-J",
        "--extractor-args",
        YTDLP_EXTRACTOR_ARGS,
    )

    fun create(config: PlayerSourcesConfig): AudioPlayerManager = DefaultAudioPlayerManager().apply {
        val mirroringAudioTrackResolver = buildMirroringResolver(config)
        // YouTube is tried first; Invidious is its fallback on load and playback failures.
        // With YouTube disabled (the VPS case) Invidious becomes the only provider.
        val youtubeChain = buildYoutubeSources(config) + listOfNotNull(buildInvidiousSource(config.invidious))
        if (youtubeChain.size == 1) {
            this.registerSourceManager(youtubeChain.single())
        } else if (youtubeChain.isNotEmpty()) {
            this.registerSourceManager(FallbackSourceManager(youtubeChain))
        }
        registerOptionalSources(config, mirroringAudioTrackResolver)
        AudioSourceManagers.registerLocalSource(this)
        // This one should be the last registered as it is used as a fallback for unknown sources,
        // and we want to make sure that all the other sources are tried first
        AudioSourceManagers.registerRemoteSources(
            /* playerManager = */
            this,
            // Exclude deprecated YoutubeAudioSourceManager to avoid conflicts with the new one
            /* ...excludedSources = */
            DeprecatedYoutubeAudioSourceManager::class.java
        )
        // The delegated HTTP source must send the instance token on proxied media URLs too.
        configureInvidiousToken(config.invidious)
    }

    private fun buildMirroringResolver(config: PlayerSourcesConfig): DefaultMirroringAudioTrackResolver {
        val providers = buildList {
            if (config.deezer.enabled) {
                add("dzisrc:" + MirroringAudioSourceManager.ISRC_PATTERN)
                add("dzsearch:" + MirroringAudioSourceManager.QUERY_PATTERN)
            }
            if (config.youtube.enabled) {
                add("ytsearch:\"" + MirroringAudioSourceManager.ISRC_PATTERN + "\"")
                add("ytsearch:" + MirroringAudioSourceManager.QUERY_PATTERN)
            }
        }.toTypedArray()
        return DefaultMirroringAudioTrackResolver(providers)
    }

    private fun DefaultAudioPlayerManager.registerOptionalSources(
        config: PlayerSourcesConfig,
        resolver: DefaultMirroringAudioTrackResolver,
    ) {
        if (config.deezer.enabled) {
            registerSourceManager(
                DeezerAudioSourceManager(config.deezer.masterDecryptionKey, config.deezer.arlToken)
            )
        }
        if (config.spotify.enabled) {
            registerSourceManager(
                SpotifySourceManager(
                    config.spotify.clientId,
                    config.spotify.clientSecret,
                    null,
                    this,
                    resolver,
                ).apply {
                    config.spotify.customEndpoint.takeIf { it.isNotEmpty() }?.let {
                        setCustomTokenEndpoint(it)
                        setPreferPartnerApi(true)
                    }
                }
            )
        }
        if (config.tidal.enabled) {
            registerSourceManager(
                TidalSourceManager(config.tidal.countryCode, { this }, resolver, config.tidal.token)
            )
        }
        config.kokoro.baseUrl.takeIf { it.isNotEmpty() }?.let { baseUrl ->
            registerSourceManager(
                KokoroSourceManager().apply {
                    this.baseUrl = baseUrl
                    defaultVoice = config.kokoro.defaultVoice
                    defaultSpeed = config.kokoro.defaultSpeed
                    defaultLangCode = config.kokoro.defaultLangCode
                }
            )
        }
    }

    private fun buildYoutubeSources(config: PlayerSourcesConfig): List<AudioSourceManager> {
        if (!config.youtube.enabled) return emptyList()

        // yt-dlp first for the shared `ytsearch:` prefix; the v2 provider takes over when the
        // subprocess fails. Its NO_TRACK result is handled by FallbackSourceManager.
        val ytdlp = YtdlpFallbackAudioSourceManager(
            YTDLP_PATH,
            YTDLP_SEARCH_LIMIT,
            YTDLP_MIX_PLAYLIST_LOAD_LIMIT,
            YTDLP_PLAYLIST_LOAD_LIMIT,
            YTDLP_ARGS.copyOf(),
            YTDLP_ARGS.copyOf(),
        )
        val options = YoutubeSourceOptions().apply {
            config.youtube.remoteCipherUrl?.let { url ->
                setRemoteCipher(url, config.youtube.remoteCipherPassword.orEmpty(), null)
            }
        }
        val youtube = YoutubeAudioSourceManager(
            options,
            Tv(),
            TvHtml5SimplyWithThumbnail(),
            WebWithThumbnail(),
            MusicWithThumbnail(),
        ).apply {
            setPlaylistPageCount(Integer.MAX_VALUE)
            config.youtube.oauth2Token?.takeIf { it.isNotBlank() }?.let { useOauth2(it, true) }
            Web.setPoTokenAndVisitorData(config.youtube.poToken, config.youtube.visitorData)
        }
        return listOf(ytdlp, youtube)
    }

    private fun buildInvidiousSource(config: InvidiousSourceConfig): InvidiousSourceManager? {
        if (!config.enabled) return null
        if (config.baseUrl.isBlank()) {
            LOG.warn("Invidious is enabled but base_url is empty; the source will not be registered")
            return null
        }
        return InvidiousSourceManager().apply {
            baseUrl = config.baseUrl
            token = config.token
            useInvidiousProxy = config.useInvidiousProxy
        }
    }

    private fun DefaultAudioPlayerManager.configureInvidiousToken(config: InvidiousSourceConfig) {
        val host = config.baseUrl.invidiousHost() ?: return
        if (!config.enabled || config.token.isBlank()) return
        val token = config.token
        // Never let the header escape to a third-party host, including Google's media servers.
        setHttpBuilderConfigurator { builder: HttpClientBuilder ->
            builder.addInterceptorFirst(invidiousTokenInterceptor(host, token))
        }
    }
}
