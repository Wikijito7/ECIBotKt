package es.wokis.player.engine.source

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** Pins the shared TTS preview used by the Kokoro metadata and the localized `/tts` label. */
class TtsTextPreviewTest {

    @Test
    fun `Given short text When previewed Then return it unchanged`() {
        assertEquals("hola mundo", ttsTextPreview("hola mundo"))
    }

    @Test
    fun `Given text of exactly the maximum length When previewed Then keep it unchanged`() {
        val text = "a".repeat(TTS_TITLE_MAX_LENGTH)

        assertEquals(text, ttsTextPreview(text))
    }

    @Test
    fun `Given text one character over the maximum When previewed Then cut and append the ellipsis`() {
        val text = "a".repeat(TTS_TITLE_MAX_LENGTH + 1)

        val preview = ttsTextPreview(text)

        assertEquals("a".repeat(TTS_TITLE_MAX_LENGTH) + "…", preview)
        assertEquals(TTS_TITLE_MAX_LENGTH + 1, preview.length)
    }

    @Test
    fun `Given text with spaces beyond the limit When previewed Then keep the leading spaces inside the cut`() {
        val text = "This is a very long text that should be truncated"

        assertEquals("This is a very long text that …", ttsTextPreview(text))
    }
}
