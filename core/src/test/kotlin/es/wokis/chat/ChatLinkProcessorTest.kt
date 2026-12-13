package es.wokis.chat

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Neutral port of the legacy Kord `MessageProcessorServiceTest`: the same 19 cases, expressed
 * against [ChatLinkProcessor.fix] plus the real `fixed_up_link` rendering instead of Discord REST.
 */
class ChatLinkProcessorTest {

    private val processor = chatLinkProcessor()

    @Test
    fun `Given message with twitter status url When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://twitter.com/status/blablabla"
        val expectedLink = "https://girlcockx.com/status/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with regular twitter url When fix is called Then don't rewrite`() {
        // Given
        val originalMessage = "https://twitter.com/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertNull(fixed)
    }

    @Test
    fun `Given message with real twitter status url format When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://twitter.com/elonmusk/status/12345"
        val expectedLink = "https://girlcockx.com/elonmusk/status/12345"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with xcom status url When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://x.com/elonmusk/status/12345"
        val expectedLink = "https://girlcockx.com/elonmusk/status/12345"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with twitter status url with query params When fix is called Then keep query params`() = runTest {
        // Given
        val originalMessage = "https://twitter.com/elonmusk/status/12345?t=abc123&s=19"
        val expectedLink = "https://girlcockx.com/elonmusk/status/12345?t=abc123&s=19"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with xcom profile url When fix is called Then don't rewrite`() {
        // Given
        val originalMessage = "https://x.com/elonmusk"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertNull(fixed)
    }

    @Test
    fun `Given message with reddit url When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://reddit.com/blablabla"
        val expectedLink = "https://rxddit.com/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with instagram picture url When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://instagram.com/p/blablabla"
        val expectedLink = "https://ddinstagram.com/p/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with regular instagram url When fix is called Then don't rewrite`() {
        // Given
        val originalMessage = "https://instagram.com/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertNull(fixed)
    }

    @Test
    fun `Given message with tiktok url When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://tiktok.com/blablabla"
        val expectedLink = "https://vxtiktok.com/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with vm tiktok url When fix is called Then rewrite the link`() = runTest {
        // Given
        val originalMessage = "https://vm.tiktok.com/blablabla"
        val expectedLink = "https://vm.vxtiktok.com/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertEquals(expectedLink, fixed)
        assertEquals(
            expectedFixedUpLink(expectedLink),
            processor.format(
                CHAT_LINK_GUILD_ID,
                FIXED_LINK_MENTION,
                requireNotNull(fixed),
            ),
        )
    }

    @Test
    fun `Given message with other url When fix is called Then leave the content untouched`() {
        // Given
        val originalMessage = "https://wokis.es/blablabla"

        // When
        val fixed = processor.fix(originalMessage)

        // Then
        assertNull(fixed)
    }

    @Test
    fun `Given message with Isaac author id When reactionsFor is called Then add reactions`() {
        // Given
        val originalMessage = "Lo que sea de mensaje"
        val authorId = 378213328570417154L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(listOf("🍆"), reactions)
    }

    @Test
    fun `Given message with Fran author id When reactionsFor is called Then add reactions`() {
        // Given
        val originalMessage = "Lo que sea de mensaje"
        val authorId = 651163679814844467L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(listOf("😢"), reactions)
    }

    @Test
    fun `Given message with Guti author id When reactionsFor is called Then add reactions`() {
        // Given
        val originalMessage = "Lo que sea de mensaje"
        val authorId = 899918332965298176L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(listOf("😭"), reactions)
    }

    @Test
    fun `Given message with France mentioned When reactionsFor is called Then add reactions`() {
        // Given
        val originalMessage = "odio francia"
        val authorId = 123123123L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(listOf("🇫🇷", "🥖", "🥐", "🍷"), reactions)
    }

    @Test
    fun `Given message with Spain mentioned When reactionsFor is called Then add reactions`() {
        // Given
        val originalMessage = "viva españa"
        val authorId = 123123123L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(listOf("🆙", "🇪🇸", "❤️‍🔥", "💃", "🥘", "🏖️", "🛌", "🇪🇦"), reactions)
    }

    @Test
    fun `Given message with Mexico mentioned When reactionsFor is called Then add reactions`() {
        // Given
        val originalMessage = "viva mexico cabrones"
        val authorId = 123123123L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(listOf("🇲🇽", "🌯", "🌮", "🫔"), reactions)
    }

    @Test
    fun `Given regular message When reactionsFor is called Then don't add any reactions`() {
        // Given
        val originalMessage = "pepe"
        val authorId = 123123123L

        // When
        val reactions = ChatLinkProcessor.reactionsFor(authorId, originalMessage)

        // Then
        assertEquals(emptyList<String>(), reactions)
    }
}
