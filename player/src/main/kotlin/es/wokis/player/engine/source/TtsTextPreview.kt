package es.wokis.player.engine.source

/** Longest snippet of the spoken text kept in a TTS track title or player label. */
const val TTS_TITLE_MAX_LENGTH: Int = 30

/**
 * Shortens [text] to [TTS_TITLE_MAX_LENGTH] characters, appending `…` when it is cut.
 *
 * Shared by the Kokoro track metadata and the localized `/tts` display label, so both stay bounded
 * and never echo a whole message back into an embed.
 */
fun ttsTextPreview(text: String): String =
    if (text.length > TTS_TITLE_MAX_LENGTH) text.take(TTS_TITLE_MAX_LENGTH) + "…" else text
