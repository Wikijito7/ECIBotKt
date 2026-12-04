package es.wokis.player.engine

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException.Severity.COMMON

/** A temporary provider rate limit; the engine waits at least [retryAfterMillis] before retrying. */
internal class RateLimitedException(
    val retryAfterMillis: Long,
) : FriendlyException("Invidious is busy; retry after ${retryAfterMillis / 1_000}s", COMMON, null)
