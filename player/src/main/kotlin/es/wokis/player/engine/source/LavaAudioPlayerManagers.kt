package es.wokis.player.engine.source

import com.github.topi314.lavasrc.deezer.DeezerAudioSourceManager
import com.github.topi314.lavasrc.mirror.DefaultMirroringAudioTrackResolver
import com.github.topi314.lavasrc.mirror.MirroringAudioSourceManager
import com.github.topi314.lavasrc.spotify.SpotifySourceManager
import com.github.topi314.lavasrc.tidal.TidalSourceManager
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers
import dev.lavalink.youtube.YoutubeAudioSourceManager
import dev.lavalink.youtube.YoutubeSourceOptions
import dev.lavalink.youtube.clients.MusicWithThumbnail
import dev.lavalink.youtube.clients.Tv
import dev.lavalink.youtube.clients.TvHtml5SimplyWithThumbnail
import dev.lavalink.youtube.clients.Web
import dev.lavalink.youtube.clients.WebWithThumbnail
import es.wokis.player.engine.config.PlayerSourcesConfig
import com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager as DeprecatedYoutubeAudioSourceManager

/**
 * Builds the same Lavaplayer source-provider graph the Kord production runtime used.
 *
 * YouTube, Deezer, Spotify, Tidal, Kokoro TTS, local files and the generic remote fallback are
 * registered exactly as before, from the shared [PlayerSourcesConfig]. The deprecated YouTube
 * source stays excluded from the remote fallback to avoid clashing with the v2 provider.
 *
 * The yt-dlp subprocess provider is registered ahead of the v2 YouTube provider as an escape
 * hatch for the failing YouTube clients. It needs the `yt-dlp` binary and a Deno/Node runtime
 * (used by yt-dlp to solve the YouTube JavaScript challenges) available inside the runtime image.
 */
internal object LavaAudioPlayerManagers {

    // Hardcoded parity with the yt-dlp server test: no new configuration keys are introduced.
    private const val YTDLP_PATH = "yt-dlp"
    private const val YTDLP_SEARCH_LIMIT = 10
    private const val YTDLP_MIX_PLAYLIST_LOAD_LIMIT = 25
    private const val YTDLP_PLAYLIST_LOAD_LIMIT = 1000

    /**
     * `tv_samsung`, `visionos` and `web_embedded` are the TV/embedded clients that returned
     * playable streams in the yt-dlp server test without a PO token. `web_embedded` keeps the
     * embedded fallback first-class, while the TV clients cover the same clients the v2 provider
     * already relies on, so the subprocess and the in-process provider stay behaviourally close.
     */
    private const val YTDLP_EXTRACTOR_ARGS = "youtube:player_client=tv_samsung,visionos,web_embedded"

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
        val trackResolverProviders = buildList {
            if (config.deezer.enabled) {
                add("dzisrc:" + MirroringAudioSourceManager.ISRC_PATTERN)
                add("dzsearch:" + MirroringAudioSourceManager.QUERY_PATTERN)
            }
            if (config.youtube.enabled) {
                add("ytsearch:\"" + MirroringAudioSourceManager.ISRC_PATTERN + "\"")
                add("ytsearch:" + MirroringAudioSourceManager.QUERY_PATTERN)
            }
        }.toTypedArray()
        val mirroringAudioTrackResolver = DefaultMirroringAudioTrackResolver(trackResolverProviders)
        if (config.youtube.enabled) {
            // Registered before the v2 YouTube provider so the shared `ytsearch:` prefix resolves
            // through yt-dlp instead of the fragile YouTube clients. The v2 provider (with its
            // OAuth, remote cipher and Tv + TV Simply + Web + Music client chain) stays registered
            // as the in-process counterpart and takes over only when yt-dlp throws (missing
            // binary, bot check, broken extraction). yt-dlp's own empty-result path is NOT a
            // fall-through: the base manager returns a non-null NO_TRACK there, which ends the
            // chain, so this ordering trades that edge case for the common subprocess failures.
            this.registerSourceManager(
                YtdlpFallbackAudioSourceManager(
                    YTDLP_PATH,
                    YTDLP_SEARCH_LIMIT,
                    YTDLP_MIX_PLAYLIST_LOAD_LIMIT,
                    YTDLP_PLAYLIST_LOAD_LIMIT,
                    // The manager keeps and exposes both arrays independently, so hand it copies
                    // instead of one shared instance shared between the load and playback paths.
                    YTDLP_ARGS.copyOf(),
                    YTDLP_ARGS.copyOf(),
                )
            )
            val youtubeOptions = YoutubeSourceOptions().apply {
                if (config.youtube.remoteCipherUrl != null) {
                    setRemoteCipher(
                        config.youtube.remoteCipherUrl,
                        config.youtube.remoteCipherPassword.orEmpty(),
                        null
                    )
                }
            }
            this.registerSourceManager(
                YoutubeAudioSourceManager(
                    youtubeOptions,
                    // Tv first: playback-only (canHandleRequest == false) but supportsOAuth ==
                    // true, so the app token covers stream resolution without touching
                    // metadata or search, which keep flowing through the clients below.
                    Tv(),
                    TvHtml5SimplyWithThumbnail(),
                    WebWithThumbnail(),
                    MusicWithThumbnail()
                ).apply {
                    setPlaylistPageCount(Integer.MAX_VALUE)
                    // Only install OAuth when a token is configured; a blank token would just
                    // reset the handler state.
                    config.youtube.oauth2Token
                        ?.takeIf { it.isNotBlank() }
                        ?.let { useOauth2(it, true) }
                    Web.setPoTokenAndVisitorData(
                        config.youtube.poToken,
                        config.youtube.visitorData
                    )
                }
            )
        }
        if (config.deezer.enabled) {
            this.registerSourceManager(
                DeezerAudioSourceManager(
                    config.deezer.masterDecryptionKey,
                    config.deezer.arlToken
                )
            )
        }
        if (config.spotify.enabled) {
            this.registerSourceManager(
                SpotifySourceManager(
                    config.spotify.clientId,
                    config.spotify.clientSecret,
                    null,
                    this,
                    mirroringAudioTrackResolver
                ).apply {
                    config.spotify.customEndpoint.takeIf { it.isNotEmpty() }?.let {
                        setCustomTokenEndpoint(it)
                        setPreferPartnerApi(true)
                    }
                }
            )
        }
        if (config.tidal.enabled) {
            this.registerSourceManager(
                TidalSourceManager(
                    config.tidal.countryCode,
                    { this },
                    mirroringAudioTrackResolver,
                    config.tidal.token
                )
            )
        }
        // Only register Kokoro TTS if base URL is configured
        config.kokoro.baseUrl.takeIf { it.isNotEmpty() }?.let { kokoroBaseUrl ->
            this.registerSourceManager(
                KokoroSourceManager().apply {
                    baseUrl = kokoroBaseUrl
                    defaultVoice = config.kokoro.defaultVoice
                    defaultSpeed = config.kokoro.defaultSpeed
                    defaultLangCode = config.kokoro.defaultLangCode
                }
            )
        }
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
    }
}
