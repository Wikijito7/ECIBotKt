package es.wokis.player.engine

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException.Severity.COMMON

/**
 * A permanent failure affecting only one track (for example, a provider that has no playable
 * stream for it). Lavaplayer's [AudioTrackEndReason][com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason]
 * enum cannot be extended, so the engine detects this exception via `onTrackException` and
 * advances to the next queued track instead of applying the transient-error retry policy.
 */
internal class NonRetryableTrackException(
    message: String,
    cause: Throwable? = null,
) : FriendlyException(message, COMMON, cause)
