package es.wokis.player.engine

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The synchronous load warning travels to the logs, so the description it embeds must identify the
 * input without leaking the TTS text or a token that rides in the query string.
 */
class LavaPlayerEngineLoadInputLoggingTest {

    @Test
    fun `Given a URL with a token query When described Then keep kind and host but drop the query`() {
        val input = "https://tts.example.net:8443/v1/audio/speech?text=super-secret-token&voice=af"

        val description = sanitizedLoadInput(input)

        assertTrue(description.startsWith("url,scheme=https,host=tts.example.net,"), description)
        assertTrue(description.contains("pathLength=16"), description)
        assertTrue(description.contains("hasQuery=true"), description)
        assertTrue(description.contains("length=${input.length}"), description)
        assertFalse(description.contains("super-secret-token"), description)
        assertFalse(description.contains("text="), description)
        assertFalse(description.contains("/v1/audio/speech"), description)
    }

    @Test
    fun `Given plain TTS text When described Then only report the text kind and length`() {
        val input = "hola jungla, esto es una frase privada"

        val description = sanitizedLoadInput(input)

        assertTrue(description.startsWith("text,length=${input.length}"), description)
        assertFalse(description.contains("jungla"), description)
        assertFalse(description.contains("privada"), description)
    }

    @Test
    fun `Given a URL that cannot be parsed When described Then fall back to the URL kind and total length`() {
        val input = "http://[invalid host/path?token=super-secret-token"

        val description = sanitizedLoadInput(input)

        assertTrue(description.startsWith("url,length=${input.length}"), description)
        assertFalse(description.contains("super-secret-token"), description)
    }

    @Test
    fun `Given a host over the logged limit When described Then truncate the host and drop the query`() {
        val longHost = "a".repeat(100) + ".example.net"
        val input = "https://$longHost/path?token=super-secret-token"

        val description = sanitizedLoadInput(input)

        assertTrue(description.contains("host=${"a".repeat(80)},"), description)
        assertFalse(description.contains(longHost), description)
        assertFalse(description.contains("super-secret-token"), description)
    }
}
