package es.wokis.player.engine.source

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

private const val UNKNOWN_AUTHOR = "Invidious"
private const val MILLIS_PER_SECOND = 1_000L

/**
 * Invidious mixed string/number fields (itag, bitrate, lengthSeconds) differ between instances.
 * Decoding them as text keeps the DTOs tolerant without echoing raw values anywhere.
 */
internal object StringOrNumberSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("StringOrNumber", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val element = decoder.decodeSerializableValue(JsonElement.serializer())
        return (element as? JsonPrimitive)?.content.orEmpty()
    }

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

@Serializable
internal data class InvidiousThumbnail(
    val url: String = "",
    val quality: String = "",
)

@Serializable
internal data class InvidiousFormat(
    val url: String = "",
    @Serializable(with = StringOrNumberSerializer::class)
    val itag: String = "",
    val type: String = "",
    val quality: String = "",
    @Serializable(with = StringOrNumberSerializer::class)
    val bitrate: String = "",
    val encoding: String = "",
) {
    val bitrateValue: Long get() = bitrate.toLongOrNull() ?: 0L

    val isAudioOnly: Boolean
        get() = type.startsWith("audio/", ignoreCase = true) || itag in AUDIO_ONLY_ITAGS

    val isOpus: Boolean
        get() = itag == OPUS_ITAG ||
            encoding.contains("opus", ignoreCase = true) ||
            type.contains("opus", ignoreCase = true)

    private companion object {
        const val OPUS_ITAG = "251"
        val AUDIO_ONLY_ITAGS = setOf("140", "141", "171", "249", "250", "251")
    }
}

@Serializable
internal data class InvidiousVideo(
    val title: String = "",
    val author: String = "",
    /** Instances return an `error` string instead of formats when the video is unavailable. */
    val error: String = "",
    @Serializable(with = StringOrNumberSerializer::class)
    val lengthSeconds: String = "",
    val videoThumbnails: List<InvidiousThumbnail> = emptyList(),
    val formatStreams: List<InvidiousFormat> = emptyList(),
    val adaptiveFormats: List<InvidiousFormat> = emptyList(),
) {
    val lengthMillis: Long get() = (lengthSeconds.toLongOrNull() ?: 0L) * MILLIS_PER_SECOND

    val artworkUrl: String? get() = videoThumbnails.firstOrNull { it.url.isNotBlank() }?.url

    /** Audio-only adaptive formats win; progressive streams are the last resort. */
    fun selectAudioUrl(baseUrl: String): String? {
        val audioOnly = adaptiveFormats
            .filter { it.isAudioOnly && it.url.isNotBlank() }
            .sortedWith(compareByDescending<InvidiousFormat> { it.bitrateValue }.thenBy { if (it.isOpus) 0 else 1 })
        val selected = audioOnly.firstOrNull()
            ?: formatStreams.filter { it.url.isNotBlank() }.maxByOrNull { it.bitrateValue }
        return selected?.url?.resolveAgainst(baseUrl)
    }
}

@Serializable
internal data class InvidiousSearchResult(
    val type: String = "",
    val title: String = "",
    val author: String = "",
    val videoId: String = "",
    @Serializable(with = StringOrNumberSerializer::class)
    val lengthSeconds: String = "",
) {
    val lengthMillis: Long get() = (lengthSeconds.toLongOrNull() ?: 0L) * MILLIS_PER_SECOND

    val isVideo: Boolean get() = type.equals("video", ignoreCase = true)

    fun displayTitle(): String = title.ifBlank { videoId }

    fun displayAuthor(): String = author.ifBlank { UNKNOWN_AUTHOR }
}

@Serializable
internal data class InvidiousPlaylist(
    val title: String = "",
    val author: String = "",
    val videos: List<InvidiousSearchResult> = emptyList(),
)

@Serializable
internal data class InvidiousChannelVideos(
    val videos: List<InvidiousSearchResult> = emptyList(),
)

@Serializable
internal data class InvidiousResolvedUrl(
    val ucid: String = "",
)

/** Accepts both `https://instance` and a bare `instance` from config.json. */
internal fun String.normalizeInvidiousBaseUrl(): String {
    val trimmed = trim()
    if (trimmed.isEmpty()) return trimmed
    val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    return withScheme.trimEnd('/')
}

internal fun String.invidiousHost(): String? =
    runCatching { URI.create(normalizeInvidiousBaseUrl()).host }.getOrNull()?.takeIf { it.isNotBlank() }

/** Invidious may hand out relative proxy URLs such as `/videoplayback?...`; keep any base subpath. */
internal fun String.resolveAgainst(baseUrl: String): String =
    runCatching { URI.create(baseUrl.normalizeInvidiousBaseUrl() + "/").resolve(trimStart('/')).toString() }
        .getOrDefault(this)

/**
 * Safety net for instances that ignore `local=true`: rewrite a direct googlevideo URL to the
 * instance's own `/videoplayback` endpoint, keeping the original signed query parameters.
 */
internal fun String.toInvidiousProxyUrl(baseUrl: String, enabled: Boolean): String {
    if (!enabled) return this
    val uri = runCatching { URI.create(this) }.getOrNull() ?: return this
    val host = uri.host.orEmpty()
    val isYouTubeMedia = host.endsWith("googlevideo.com", ignoreCase = true) ||
        host.endsWith(".youtube.com", ignoreCase = true)
    return if (isYouTubeMedia) buildProxyUrl(baseUrl, host, uri.rawQuery.orEmpty()) else this
}

private fun buildProxyUrl(baseUrl: String, host: String, query: String): String {
    val queryPart = query.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
    val hostPart = if (query.contains("host=", ignoreCase = true)) {
        ""
    } else {
        (if (query.isEmpty()) "?" else "&") + "host=$host"
    }
    return baseUrl.normalizeInvidiousBaseUrl() + "/videoplayback$queryPart$hostPart"
}
