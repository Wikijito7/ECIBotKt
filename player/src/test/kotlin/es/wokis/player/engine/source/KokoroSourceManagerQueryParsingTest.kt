package es.wokis.player.engine.source

import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.track.AudioReference
import io.mockk.mockk
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Pins the kokoro URL query parsing contract: the raw query is split on `&` before any decoding,
 * every value is decoded exactly once, and text is mandatory.
 */
class KokoroSourceManagerQueryParsingTest {

    private val sourceManager = KokoroSourceManager()
    private val manager = mockk<DefaultAudioPlayerManager>()

    @Test
    fun `Given an escaped percent sign When loadItem is called Then decode it back to a literal percent`() {
        // Given
        val reference = AudioReference("kokoro://?text=100%25%20de%20descuento", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("100% de descuento", actual.rawText)
        assertEquals("TTS Message: 100% de descuento", actual.info.title)
    }

    @Test
    fun `Given encoded ampersand in text When loadItem is called Then keep it inside the text instead of splitting`() {
        // Given
        val reference = AudioReference("kokoro://?text=rock%26roll", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("rock&roll", actual.rawText)
        assertEquals("em_santa", actual.voice)
    }

    @Test
    fun `Given an encoded voice parameter inside text When loadItem is called Then never treat it as an injected parameter`() {
        // Given - `%26voice%3Devil` must decode into the text, not become a real voice parameter
        val reference = AudioReference("kokoro://?text=hola%20%26voice%3Devil", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("hola &voice=evil", actual.rawText)
        assertEquals("em_santa", actual.voice)
    }

    @Test
    fun `Given an encoded equals sign in text When loadItem is called Then keep it inside the text value`() {
        // Given
        val reference = AudioReference("kokoro://?text=a%3Db", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("a=b", actual.rawText)
        assertEquals("em_santa", actual.voice)
    }

    @Test
    fun `Given an encoded plus sign When loadItem is called Then decode it exactly once into a literal plus`() {
        // Given - `%2B` is a plus; a second decode would wrongly turn it into a space
        val reference = AudioReference("kokoro://?text=2%2B2%3D4", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("2+2=4", actual.rawText)
    }

    @Test
    fun `Given plus and percent encoded spaces When loadItem is called Then decode both to spaces`() {
        // Given
        val reference = AudioReference("kokoro://?text=Hello+World%20Again", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("Hello World Again", actual.rawText)
    }

    @Test
    fun `Given an encoded hash in text When loadItem is called Then keep it as text and cut only a real fragment`() {
        // Given
        val reference = AudioReference("kokoro://?text=sharp%23tag", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("sharp#tag", actual.rawText)
    }

    @Test
    fun `Given a real fragment after the query When loadItem is called Then ignore the fragment`() {
        // Given
        val reference = AudioReference("kokoro://?text=Hello#voice=af_sarah", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("Hello", actual.rawText)
        assertEquals("em_santa", actual.voice)
    }

    @Test
    fun `Given duplicate text parameters When loadItem is called Then the last value wins`() {
        // Given
        val reference = AudioReference("kokoro://?text=first&text=second", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("second", actual.rawText)
        assertEquals("TTS Message: second", actual.info.title)
    }

    @Test
    fun `Given duplicate optional parameters When loadItem is called Then the last value wins for voice speed and lang`() {
        // Given
        val identifier = "kokoro://?text=Hello&voice=af_sarah&voice=em_alex&speed=1.5&speed=0.5&lang=a&lang=z"
        val reference = AudioReference(identifier, null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("em_alex", actual.voice)
        assertEquals(0.5f, actual.speed)
        assertEquals("z", actual.langCode)
    }

    @Test
    fun `Given an empty voice parameter When loadItem is called Then fall back to the default voice`() {
        // Given
        val reference = AudioReference("kokoro://?text=Hello&voice=", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("Hello", actual.rawText)
        assertEquals("em_santa", actual.voice)
    }

    @Test
    fun `Given a parameter without a value separator When loadItem is called Then ignore that parameter`() {
        // Given
        val reference = AudioReference("kokoro://?text=Hello&orphan", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("Hello", actual.rawText)
        assertEquals("em_santa", actual.voice)
    }

    @Test
    fun `Given text is not the first parameter When loadItem is called Then find it regardless of order`() {
        // Given
        val reference = AudioReference("kokoro://?voice=af_sarah&speed=1.2&text=Hello", null)

        // When
        val actual = sourceManager.loadItem(manager, reference)

        // Then
        assertTrue(actual is KokoroAudioTrack)
        assertEquals("Hello", actual.rawText)
        assertEquals("af_sarah", actual.voice)
        assertEquals(1.2f, actual.speed)
    }

    @Test
    fun `Given a kokoro URL without any query When loadItem is called Then throw missing text`() {
        // Given
        val reference = AudioReference("kokoro://", null)

        // When
        val failure = assertFailsWith<IllegalArgumentException> {
            sourceManager.loadItem(manager, reference)
        }

        // Then
        assertEquals("Missing ?text= in kokoro URL", failure.message)
    }
}
