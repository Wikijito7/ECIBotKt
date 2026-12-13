package es.wokis.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Pins the legacy regex quirks that the neutral port must preserve: first-family-wins precedence,
 * the unescaped dots inside the built regexes and the case-sensitive `https://` gate.
 */
class ChatLinkProcessorQuirksTest {

    private val processor = chatLinkProcessor()

    @Test
    fun `Given twitter and reddit links together When fix is called Then the first family wins`() {
        // Given
        val originalMessage = "https://twitter.com/elonmusk/status/12345 https://reddit.com/r/wokis"
        val expected = "https://girlcockx.com/elonmusk/status/12345 https://reddit.com/r/wokis"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expected, fixed)
    }

    @Test
    fun `Given a literal twitter link and an unescaped-dot variant When fix is called Then both are rewritten`() {
        // Given a first literal link passes the gate, then the unescaped `.` in the built regex
        // also matches `https://twitterXcom/...`.
        val originalMessage = "https://twitter.com/elonmusk/status/12345 https://twitterXcom/profile"
        val expected = "https://girlcockx.com/elonmusk/status/12345 https://girlcockx.com/profile"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expected, fixed)
    }

    @Test
    fun `Given an uppercase or plain-http link When fix is called Then only lowercase https is processed`() {
        // Given
        val plainHttp = "http://twitter.com/elonmusk/status/12345"
        val uppercase = "HTTPS://TWITTER.COM/elonmusk/status/12345"

        // When
        val fixedPlainHttp = processor.fix(plainHttp)
        val fixedUppercase = processor.fix(uppercase)

        // Then
        assertNull(fixedPlainHttp)
        assertNull(fixedUppercase)
    }
}
