package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.io.HttpClientTools
import com.sedmelluq.discord.lavaplayer.tools.io.HttpConfigurable
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterfaceManager
import com.sedmelluq.discord.lavaplayer.track.AudioItem
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo
import org.apache.http.client.config.RequestConfig
import org.apache.http.impl.client.HttpClientBuilder
import java.io.DataInput
import java.io.DataOutput
import java.net.URLDecoder
import java.util.function.Consumer
import java.util.function.Function
import kotlin.text.Charsets.UTF_8

private const val DEFAULT_VOICE = "em_santa"
private const val DEFAULT_LANG_CODE = "e"
private const val CONNECT_TIMEOUT_MILLIS = 30_000
private const val SOCKET_TIMEOUT_MILLIS = 120_000
private const val CONNECTION_REQUEST_TIMEOUT_MILLIS = 30_000
private const val TTS_TITLE_MAX_LENGTH = 30
private const val KOKORO_SCHEME = "kokoro://"
private const val QUERY_START = '?'
private const val FRAGMENT_START = '#'
private const val PARAMETER_SEPARATOR = "&"
private const val KEY_VALUE_SEPARATOR = "="
private const val TEXT_PARAMETER = "text"
private const val VOICE_PARAMETER = "voice"
private const val SPEED_PARAMETER = "speed"
private const val LANG_PARAMETER = "lang"

internal class KokoroSourceManager : AudioSourceManager, HttpConfigurable {
    private val httpInterfaceManager: HttpInterfaceManager = HttpClientTools.createDefaultThreadLocalManager()

    var baseUrl: String = ""
    var defaultVoice: String = ""
    var defaultSpeed: Float = 1.0f
    var defaultLangCode: String = ""

    init {
        // Configure extended timeouts for TTS generation
        // Long text can take 30+ seconds to generate
        configureRequests { config ->
            RequestConfig.copy(config)
                .setConnectTimeout(CONNECT_TIMEOUT_MILLIS)
                .setSocketTimeout(SOCKET_TIMEOUT_MILLIS)
                .setConnectionRequestTimeout(CONNECTION_REQUEST_TIMEOUT_MILLIS)
                .build()
        }
    }

    override fun getSourceName(): String = "kokoro"

    override fun loadItem(manager: AudioPlayerManager, reference: AudioReference): AudioItem? {
        if (!reference.identifier.startsWith(KOKORO_SCHEME)) return null

        // Expect format: kokoro://?text=URL_ENCODED_TEXT&voice=VOICE&speed=SPEED&lang=LANG
        // Split the raw (still encoded) query once: an encoded `%26` in the text never splits parameters.
        val parameters = reference.identifier.parseQueryParameters()

        val bodyRaw = parameters[TEXT_PARAMETER]
            ?: throw IllegalArgumentException("Missing ?text= in kokoro URL")

        // Parse optional parameters
        val voice = parameters[VOICE_PARAMETER]?.takeIf { it.isNotEmpty() }
            ?: defaultVoice.takeIf { it.isNotEmpty() }
            ?: DEFAULT_VOICE
        val speed = parameters[SPEED_PARAMETER]?.toFloatOrNull() ?: defaultSpeed
        val langCode = parameters[LANG_PARAMETER]?.takeIf { it.isNotEmpty() }
            ?: defaultLangCode.takeIf { it.isNotEmpty() }
            ?: DEFAULT_LANG_CODE

        return KokoroAudioTrack(buildTrackInfo(reference, bodyRaw), this).apply {
            baseUrl = this@KokoroSourceManager.baseUrl
            rawText = bodyRaw
            this.voice = voice
            this.speed = speed
            this.langCode = langCode
        }
    }

    /**
     * Decodes each parameter value exactly once from the raw query, so encoded separators (`%26`, `%3D`)
     * and escaped percent signs (`%25`) survive intact.
     */
    private fun String.parseQueryParameters(): Map<String, String> =
        substringAfter(QUERY_START, "")
            .substringBefore(FRAGMENT_START)
            .split(PARAMETER_SEPARATOR)
            .mapNotNull { parameter ->
                val separatorIndex = parameter.indexOf(KEY_VALUE_SEPARATOR)
                if (separatorIndex <= 0) return@mapNotNull null
                val key = parameter.substring(0, separatorIndex)
                val value = parameter.substring(separatorIndex + KEY_VALUE_SEPARATOR.length)
                key to URLDecoder.decode(value, UTF_8)
            }
            .toMap()

    override fun isTrackEncodable(track: AudioTrack): Boolean = true

    // Kokoro tracks are synthesised on demand and never serialised back into a stream.
    override fun encodeTrack(track: AudioTrack, output: DataOutput) = Unit

    override fun decodeTrack(trackInfo: AudioTrackInfo, input: DataInput): AudioTrack =
        KokoroAudioTrack(trackInfo, this)

    override fun shutdown() {
        httpInterfaceManager.close()
    }

    override fun configureRequests(configurator: Function<RequestConfig, RequestConfig>) {
        httpInterfaceManager.configureRequests(configurator)
    }

    override fun configureBuilder(configurator: Consumer<HttpClientBuilder>) {
        httpInterfaceManager.configureBuilder(configurator)
    }

    fun getHttpInterface() = httpInterfaceManager.getInterface()

    private fun buildTrackInfo(reference: AudioReference, rawText: String): AudioTrackInfo {
        // Generate title: "TTS Message: first 30 chars…"
        val title = if (rawText.length > TTS_TITLE_MAX_LENGTH) {
            "TTS Message: ${rawText.take(TTS_TITLE_MAX_LENGTH)}…"
        } else {
            "TTS Message: $rawText"
        }

        return AudioTrackInfo(
            title,
            "Kokoro",
            Long.MAX_VALUE,
            reference.identifier,
            true,
            reference.identifier
        )
    }
}
