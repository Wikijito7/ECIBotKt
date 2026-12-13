package es.wokis.jda.message

import es.wokis.chat.ChatLinkProcessor
import es.wokis.domain.model.GuildId
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion
import net.dv8tion.jda.api.entities.emoji.Emoji
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.requests.RestAction
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

class JdaChatMessageListenerTest {

    private val processor: ChatLinkProcessor = mockk()

    @Test
    fun `Given a bot author When a message arrives Then skip the whole pipeline`() {
        // Given
        val called = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        every { processor.fix(any()) } answers {
            called.countDown()
            FIXED_LINK
        }
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message, bot = true))

            // Then
            assertFalse(called.await(200, TimeUnit.MILLISECONDS), "bot messages must not reach the processor")
            verify(exactly = 0) { processor.fix(any()) }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given a webhook message When a message arrives Then skip the whole pipeline`() {
        // Given
        val called = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        every { processor.fix(any()) } answers {
            called.countDown()
            FIXED_LINK
        }
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message, webhook = true))

            // Then
            assertFalse(called.await(200, TimeUnit.MILLISECONDS), "webhook messages must not reach the processor")
            verify(exactly = 0) { processor.fix(any()) }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given processable raw content When a guild message arrives Then read contentRaw and delete before sending`() {
        // Given
        val events = CopyOnWriteArrayList<String>()
        val sent = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        val channel: MessageChannelUnion = mockk()
        val guildId = GuildId(GUILD_ID.toULong())
        every { message.channel } returns channel
        every { message.delete() } returns succeedingAuditableAction("delete", events)
        every { channel.sendMessage(TEXT) } returns succeedingMessageAction("send", events, sent)
        every { processor.fix(RAW_CONTENT) } returns FIXED_LINK
        coEvery { processor.format(guildId, MENTION, FIXED_LINK) } returns TEXT
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message))
            assertTrue(sent.await(2, TimeUnit.SECONDS), "the listener never reposted the fixed link")

            // Then
            assertEquals(listOf("delete", "send"), events)
            verify(exactly = 1) { processor.fix(RAW_CONTENT) }
            coVerify(exactly = 1) { processor.format(guildId, MENTION, FIXED_LINK) }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given a fixed link When reposting Then delete happens before the new message is sent`() {
        // Given
        val events = CopyOnWriteArrayList<String>()
        val sent = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        val channel: MessageChannelUnion = mockk()
        every { message.channel } returns channel
        every { message.delete() } returns succeedingAuditableAction("delete", events)
        every { channel.sendMessage(TEXT) } returns succeedingMessageAction("send", events, sent)
        every { processor.fix(RAW_CONTENT) } returns FIXED_LINK
        coEvery { processor.format(any(), any(), any()) } returns TEXT
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message))
            assertTrue(sent.await(2, TimeUnit.SECONDS), "the listener never reposted the fixed link")

            // Then
            assertEquals(listOf("delete", "send"), events)
            verifyOrder {
                message.delete()
                channel.sendMessage(TEXT)
            }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given an author with reactions and a fixed link When a message arrives Then react before deleting`() {
        // Given
        val events = CopyOnWriteArrayList<String>()
        val sent = CountDownLatch(1)
        val reactions = CopyOnWriteArrayList<Emoji>()
        val message = message(RAW_CONTENT, authorId = FRAN_ID)
        val channel: MessageChannelUnion = mockk()
        val reactionAction = succeedingRestAction("reaction", events)
        every { message.addReaction(any()) } answers {
            reactions += firstArg<Emoji>()
            reactionAction
        }
        every { message.channel } returns channel
        every { message.delete() } returns succeedingAuditableAction("delete", events)
        every { channel.sendMessage(TEXT) } returns succeedingMessageAction("send", events, sent)
        every { processor.fix(RAW_CONTENT) } returns FIXED_LINK
        coEvery { processor.format(any(), any(), any()) } returns TEXT
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message))
            assertTrue(sent.await(2, TimeUnit.SECONDS), "the listener never reposted the fixed link")

            // Then
            assertEquals(listOf("reaction", "delete", "send"), events)
            assertEquals(listOf("😢"), reactions.map { it.name })
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given a failing reaction When a message arrives Then the fixed link is still reposted`() {
        // Given
        val events = CopyOnWriteArrayList<String>()
        val sent = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = FRAN_ID)
        val channel: MessageChannelUnion = mockk()
        every { message.addReaction(any()) } returns failingRestAction("reaction-failed", events)
        every { message.channel } returns channel
        every { message.delete() } returns succeedingAuditableAction("delete", events)
        every { channel.sendMessage(TEXT) } returns succeedingMessageAction("send", events, sent)
        every { processor.fix(RAW_CONTENT) } returns FIXED_LINK
        coEvery { processor.format(any(), any(), any()) } returns TEXT
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message))
            assertTrue(sent.await(2, TimeUnit.SECONDS), "a failed reaction must not skip the repost")

            // Then
            assertEquals(listOf("reaction-failed", "delete", "send"), events)
            verify(exactly = 1) { channel.sendMessage(TEXT) }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given a failing delete When a message arrives Then the repost failure is contained`() {
        // Given
        val events = CopyOnWriteArrayList<String>()
        val deletionFailed = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        val channel: MessageChannelUnion = mockk()
        every { message.channel } returns channel
        every { message.delete() } returns failingAuditableAction("delete-failed", events, deletionFailed)
        every { channel.sendMessage(TEXT) } returns succeedingMessageAction("send", events)
        every { processor.fix(RAW_CONTENT) } returns FIXED_LINK
        coEvery { processor.format(any(), any(), any()) } returns TEXT
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message))
            assertTrue(deletionFailed.await(2, TimeUnit.SECONDS), "the delete step never ran")

            // Then
            assertEquals(listOf("delete-failed"), events)
            verify(exactly = 0) { channel.sendMessage(any<String>()) }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given a direct message When the link is processed Then format with a null guild id`() {
        // Given
        val sent = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        val channel: MessageChannelUnion = mockk()
        every { message.channel } returns channel
        every { message.delete() } returns succeedingAuditableAction("delete", CopyOnWriteArrayList())
        every { channel.sendMessage(TEXT) } returns succeedingMessageAction("send", CopyOnWriteArrayList(), sent)
        every { processor.fix(RAW_CONTENT) } returns FIXED_LINK
        coEvery { processor.format(null, MENTION, FIXED_LINK) } returns TEXT
        val listener = JdaChatMessageListener(processor)

        // When
        try {
            listener.onMessageReceived(event(message, fromGuild = false))
            assertTrue(sent.await(2, TimeUnit.SECONDS), "the DM was never reposted")

            // Then
            coVerify(exactly = 1) { processor.format(null, MENTION, FIXED_LINK) }
            verify(exactly = 1) { channel.sendMessage(TEXT) }
        } finally {
            listener.close()
        }
    }

    @Test
    fun `Given a closed listener When a message arrives Then the scope is cancelled and nothing is processed`() {
        // Given
        val called = CountDownLatch(1)
        val message = message(RAW_CONTENT, authorId = REGULAR_AUTHOR_ID)
        every { processor.fix(any()) } answers {
            called.countDown()
            FIXED_LINK
        }
        val listener = JdaChatMessageListener(processor)
        listener.close()

        // When
        listener.onMessageReceived(event(message))

        // Then
        assertFalse(listener.scope().isActive, "close must cancel the listener scope")
        assertFalse(called.await(200, TimeUnit.MILLISECONDS), "a closed listener must not process messages")
        verify(exactly = 0) { processor.fix(any()) }
    }

    private fun message(contentRaw: String, authorId: Long): Message {
        val author: User = mockk()
        every { author.idLong } returns authorId
        every { author.asMention } returns MENTION
        val message: Message = mockk()
        // `content` is intentionally left unstubbed: production must read `contentRaw`.
        every { message.contentRaw } returns contentRaw
        every { message.author } returns author
        return message
    }

    private fun event(
        message: Message,
        bot: Boolean = false,
        webhook: Boolean = false,
        fromGuild: Boolean = true,
        guildId: Long = GUILD_ID,
    ): MessageReceivedEvent {
        val author: User = mockk()
        every { author.isBot } returns bot
        val event: MessageReceivedEvent = mockk()
        every { event.author } returns author
        every { event.isWebhookMessage } returns webhook
        every { event.message } returns message
        every { event.isFromGuild } returns fromGuild
        if (fromGuild) {
            val guild: Guild = mockk()
            every { guild.idLong } returns guildId
            every { event.guild } returns guild
        }
        return event
    }

    private fun succeedingRestAction(
        label: String,
        events: MutableList<String>,
    ): RestAction<Void> {
        val action = mockk<RestAction<Void>>()
        every { action.queue(any(), any()) } answers {
            events += label
            firstArg<Consumer<Any?>>().accept(null)
        }
        return action
    }

    private fun succeedingAuditableAction(
        label: String,
        events: MutableList<String>,
    ): AuditableRestAction<Void> {
        val action = mockk<AuditableRestAction<Void>>()
        every { action.queue(any(), any()) } answers {
            events += label
            firstArg<Consumer<Any?>>().accept(null)
        }
        return action
    }

    private fun succeedingMessageAction(
        label: String,
        events: MutableList<String>,
        completion: CountDownLatch? = null,
    ): MessageCreateAction {
        val action = mockk<MessageCreateAction>()
        every { action.queue(any(), any()) } answers {
            events += label
            firstArg<Consumer<Any?>>().accept(null)
            completion?.countDown()
        }
        return action
    }

    private fun failingRestAction(
        label: String,
        events: MutableList<String>,
    ): RestAction<Void> {
        val action = mockk<RestAction<Void>>()
        every { action.queue(any(), any()) } answers {
            events += label
            secondArg<Consumer<Throwable>>().accept(IllegalStateException("$label failed"))
        }
        return action
    }

    private fun failingAuditableAction(
        label: String,
        events: MutableList<String>,
        completion: CountDownLatch? = null,
    ): AuditableRestAction<Void> {
        val action = mockk<AuditableRestAction<Void>>()
        every { action.queue(any(), any()) } answers {
            events += label
            secondArg<Consumer<Throwable>>().accept(IllegalStateException("$label failed"))
            completion?.countDown()
        }
        return action
    }

    private fun JdaChatMessageListener.scope(): CoroutineScope =
        JdaChatMessageListener::class.java
            .getDeclaredField("scope")
            .apply { isAccessible = true }
            .get(this) as CoroutineScope

    private companion object {
        private const val GUILD_ID = 42L
        private const val REGULAR_AUTHOR_ID = 123123123L
        private const val FRAN_ID = 651163679814844467L
        private const val RAW_CONTENT = "https://twitter.com/elonmusk/status/12345"
        private const val FIXED_LINK = "https://girlcockx.com/elonmusk/status/12345"
        private const val MENTION = "@manolete"
        private const val TEXT = "Post enviado por $MENTION con el enlace arreglado:\n$FIXED_LINK"
    }
}
