package es.wokis.player.engine.source

import java.net.URI
import java.net.URLDecoder
import kotlin.text.Charsets.UTF_8

private const val SEARCH_PREFIX = "ytsearch:"
private const val INVIDIOUS_SEARCH_PREFIX = "ivsearch:"
private const val INVIDIOUS_SCHEME = "invidious://"
private const val WATCH_PATH = "/watch"
private const val PLAYLIST_PATH = "/playlist"
private const val QUERY_START = '?'
private const val FRAGMENT_START = '#'
private const val PARAMETER_SEPARATOR = '&'
private const val KEY_VALUE_SEPARATOR = '='
private const val PATH_SEPARATOR = '/'

private val HTTP_SCHEMES = setOf("http", "https")

internal sealed interface InvidiousTarget {
    data class Video(val videoId: String, val canonicalUri: String) : InvidiousTarget
    data class Search(val query: String) : InvidiousTarget
    data class Playlist(val playlistId: String, val sourceUrl: String) : InvidiousTarget
    data class Channel(val channelId: String, val sourceUrl: String) : InvidiousTarget
}

private data class HttpTarget(
    val host: String,
    val path: String,
    val parameters: Map<String, String>,
    val sourceUrl: String,
)

/**
 * Decides whether a load request belongs to Invidious. Standard YouTube URLs, `ytsearch:`
 * queries and playlist URLs are claimed when Invidious is enabled, so the direct YouTube
 * provider never gets a chance to hit an IP block first.
 *
 * Media URLs on the Invidious host are deliberately ignored: the delegated HTTP source loads
 * them, and claiming them here would recurse forever.
 */
internal object InvidiousIdentifierParser {

    private val youTubeHosts = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "youtube-nocookie.com",
        "www.youtube-nocookie.com",
    )
    private val embeddedIdSegments = setOf("embed", "shorts", "live", "v")
    private val channelPrefixes = listOf("/channel/", "/c/", "/user/")

    fun parse(identifier: String, invidiousHost: String? = null): InvidiousTarget? {
        val input = identifier.trim()
        return parseSearch(input)
            ?: parseVideoIdScheme(input)?.let(::video)
            ?: httpTarget(input, invidiousHost)?.let(::parsePage)
    }

    fun canonicalUri(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"

    private fun parseSearch(input: String): InvidiousTarget.Search? {
        val prefix = listOf(SEARCH_PREFIX, INVIDIOUS_SEARCH_PREFIX)
            .firstOrNull { input.startsWith(it, ignoreCase = true) }
            ?: return null
        val query = input.substring(prefix.length).trim().trim('"')
        return InvidiousTarget.Search(query).takeIf { it.query.isNotBlank() }
    }

    private fun parseVideoIdScheme(input: String): String? =
        input.takeIf { it.startsWith(INVIDIOUS_SCHEME, ignoreCase = true) }
            ?.substring(INVIDIOUS_SCHEME.length)
            ?.substringBefore(QUERY_START)
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    private fun httpTarget(input: String, invidiousHost: String?): HttpTarget? =
        runCatching { URI.create(input) }.getOrNull()
            ?.takeIf { it.scheme?.lowercase() in HTTP_SCHEMES }
            ?.let { uri -> uri.host?.lowercase()?.let { host -> Triple(uri, host, host.equals(invidiousHost, true)) } }
            ?.takeIf { (_, host, isInvidious) ->
                isInvidious || host in youTubeHosts ||
                    host.endsWith(".youtube.com") || host.endsWith(".youtube-nocookie.com")
            }
            ?.takeIf { (uri, _, isInvidious) -> !isInvidious || isInvidiousPage(uri.rawPath.orEmpty()) }
            ?.let { (uri, host, _) ->
                HttpTarget(
                    host = host,
                    path = uri.rawPath.orEmpty(),
                    parameters = uri.rawQuery.orEmpty().parseQueryParameters(),
                    sourceUrl = input.substringBefore(FRAGMENT_START),
                )
            }

    private fun isInvidiousPage(path: String): Boolean =
        path == WATCH_PATH || path == PLAYLIST_PATH ||
            channelPrefixes.any { path.startsWith(it) } ||
            path.trim(PATH_SEPARATOR).startsWith("@")

    private fun parsePage(target: HttpTarget): InvidiousTarget? =
        if (target.path == PLAYLIST_PATH) {
            target.parameters["list"]?.takeIf { it.isNotBlank() }
                ?.let { InvidiousTarget.Playlist(it, target.sourceUrl) }
        } else {
            extractChannelId(target.path)?.let { InvidiousTarget.Channel(it, target.sourceUrl) }
                ?: videoIdOf(target)?.let(::video)
        }

    private fun extractChannelId(path: String): String? {
        val segments = path.trim(PATH_SEPARATOR).split(PATH_SEPARATOR)
        return when (segments.firstOrNull()) {
            "channel", "c", "user" -> segments.getOrNull(1)?.takeIf { it.isNotBlank() }
            else -> segments.firstOrNull()?.takeIf { it.startsWith("@") }
        }
    }

    private fun videoIdOf(target: HttpTarget): String? =
        target.parameters["v"]?.takeIf { it.isNotBlank() }
            ?: extractPathVideoId(target.host, target.path)

    private fun extractPathVideoId(host: String, path: String): String? {
        val segments = path.trim(PATH_SEPARATOR).split(PATH_SEPARATOR)
        return if (host == "youtu.be") {
            segments.firstOrNull()?.takeIf { it.isNotBlank() }
        } else {
            segments.takeIf { it.size >= 2 && it[0] in embeddedIdSegments }?.get(1)
        }
    }
}

private fun video(videoId: String): InvidiousTarget.Video =
    InvidiousTarget.Video(videoId, InvidiousIdentifierParser.canonicalUri(videoId))

private fun String.parseQueryParameters(): Map<String, String> =
    split(PARAMETER_SEPARATOR)
        .mapNotNull { parameter ->
            val separatorIndex = parameter.indexOf(KEY_VALUE_SEPARATOR)
            if (separatorIndex <= 0) return@mapNotNull null
            val key = URLDecoder.decode(parameter.substring(0, separatorIndex), UTF_8)
            val value = URLDecoder.decode(
                parameter.substring(separatorIndex + 1).substringBefore(FRAGMENT_START),
                UTF_8,
            )
            key to value
        }
        .toMap()
