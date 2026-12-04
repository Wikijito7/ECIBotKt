package es.wokis.chat

import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import java.util.regex.Pattern

private const val FIXED_UP_LINK_KEY = "fixed_up_link"

private const val GIRLCOCKX_URL = "https://girlcockx.com/"
private const val DDINSTAGRAM_URL = "https://ddinstagram.com"
private const val RXDDIT_URL = "https://rxddit.com"
private const val TIKTOK_DOMAIN = "tiktok.com/"
private const val VXTIKTOK_URL = "vxtiktok.com/"

private const val TWITTER_STATUS_PATH = "/status/"

private const val ISAAC_ID = 378213328570417154L
private const val FRAN_ID = 651163679814844467L
private const val GUTI_ID = 899918332965298176L

private const val FRANCE = "francia"
private const val SPAIN = "españa"

private val MEXICO_PATTERN = Pattern.compile("m[eé]xico", Pattern.CASE_INSENSITIVE).toRegex()

private fun List<String>.asRegex() = Regex("(${joinToString(separator = "|")})")

/**
 * Gateway-neutral fixed-link rewriting and reaction spec shared by the Kord and JDA runtimes.
 *
 * The rules reproduce the legacy Kord `MessageProcessorService` exactly, including unescaped dots
 * in the built regexes, the twitter `/status/` gate and the first-family-wins precedence.
 */
class ChatLinkProcessor(private val localizationService: GuildLocalizationService) {

    private val twitterLinks = listOf(
        "https://x.com/",
        "https://www.x.com/",
        "https://twitter.com/",
        "https://www.twitter.com/",
    )
    private val instagramStartLinks = listOf(
        "https://instagram.com",
        "https://www.instagram.com",
    )
    private val instagramStatusLinks = listOf(
        "/p/",
        "/tv/",
        "/reel/",
        "/reels/",
        "/stories/",
    )
    private val instagramLinks = instagramStartLinks.flatMap { start ->
        instagramStatusLinks.map { status -> start + status }
    }
    private val redditLinks = listOf(
        "https://www.reddit.com",
        "https://reddit.com",
    )
    private val tiktokLinks = listOf(
        "https://www.tiktok.com",
        "https://tiktok.com",
        "https://vm.tiktok.com",
        "https://vt.tiktok.com",
    )
    private val linksToProcess = listOf(twitterLinks, instagramLinks, redditLinks, tiktokLinks).flatten()

    /** Returns the rewritten content, or null when the message carries no processable link. */
    fun fix(content: String): String? {
        if (!shouldBeProcessed(content)) return null
        return when {
            twitterLinks.any { content.contains(it) } ->
                content.replace(twitterLinks.asRegex(), GIRLCOCKX_URL)

            instagramLinks.any { content.contains(it) } ->
                content.replace(instagramStartLinks.asRegex(), DDINSTAGRAM_URL)

            redditLinks.any { content.contains(it) } ->
                content.replace(redditLinks.asRegex(), RXDDIT_URL)

            tiktokLinks.any { content.contains(it) } ->
                content.replace(TIKTOK_DOMAIN, VXTIKTOK_URL)

            else -> null
        }
    }

    /** Renders the legacy `fixed_up_link` response with the Kord locale parity (guild default null). */
    suspend fun format(guildId: GuildId?, mention: String?, fixed: String): String =
        localizationService.getStringFormat(
            key = FIXED_UP_LINK_KEY,
            guildId = guildId,
            guildDefaultLocale = null,
            arguments = arrayOf(mention.orEmpty(), fixed),
        )

    private fun shouldBeProcessed(content: String): Boolean {
        if (twitterLinks.any { content.contains(it) }) {
            return content.contains(TWITTER_STATUS_PATH)
        }
        return linksToProcess.any { content.contains(it) }
    }

    companion object {

        /** Emojis the legacy Kord runtime added to a non-bot message, author match first. */
        fun reactionsFor(authorId: Long, content: String): List<String> = when {
            authorId == ISAAC_ID -> listOf("🍆")
            authorId == FRAN_ID -> listOf("😢")
            authorId == GUTI_ID -> listOf("😭")
            content.contains(FRANCE, ignoreCase = true) -> listOf("🇫🇷", "🥖", "🥐", "🍷")
            content.contains(SPAIN, ignoreCase = true) -> listOf(
                "🆙",
                "🇪🇸",
                "❤️‍🔥",
                "💃",
                "🥘",
                "🏖️",
                "🛌",
                "🇪🇦",
            )

            content.contains(MEXICO_PATTERN) -> listOf("🇲🇽", "🌯", "🌮", "🫔")
            else -> emptyList()
        }
    }
}
