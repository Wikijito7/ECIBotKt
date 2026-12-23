package es.wokis.jda.voice

import es.wokis.jda.player.JdaPlayerRuntime
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.SelfUser
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test

/**
 * Kord parity for the bot's own `VoiceStateUpdateEvent`: a self leave (or a move to no channel) is
 * forwarded once, a self join and any other member are ignored, and a runtime failure never escapes.
 */
class JdaSelfVoiceStateListenerTest {

    private val runtime: JdaPlayerRuntime = mockk()
    private val listener = JdaSelfVoiceStateListener(runtime)
    private val selfUser: SelfUser = mockk()
    private val jda: JDA = mockk()
    private val guild: Guild = mockk()

    init {
        every { selfUser.idLong } returns SELF_USER_ID
        every { jda.selfUser } returns selfUser
        every { guild.idLong } returns GUILD_ID
    }

    @Test
    fun `Given the bot leaves a voice channel When the event arrives Then stop the guild player once`() {
        listener.onGuildVoiceUpdate(eventOf(memberId = SELF_USER_ID, joinedChannel = null))

        verify(exactly = 1) { runtime.handleSelfVoiceDisconnected(guild) }
    }

    @Test
    fun `Given the bot is moved out of voice When the event arrives Then stop the guild player once`() {
        val leftChannel: AudioChannelUnion = mockk()

        listener.onGuildVoiceUpdate(
            eventOf(memberId = SELF_USER_ID, joinedChannel = null, leftChannel = leftChannel),
        )

        verify(exactly = 1) { runtime.handleSelfVoiceDisconnected(guild) }
    }

    @Test
    fun `Given the bot leaves a voice channel with no left channel When the event arrives Then forward the disconnect once`() {
        listener.onGuildVoiceUpdate(
            eventOf(memberId = SELF_USER_ID, joinedChannel = null, leftChannel = null),
        )

        verify(exactly = 1) { runtime.handleSelfVoiceDisconnected(guild) }
    }

    @Test
    fun `Given another member leaves a voice channel When the event arrives Then ignore it`() {
        listener.onGuildVoiceUpdate(eventOf(memberId = OTHER_USER_ID, joinedChannel = null))

        verify(exactly = 0) { runtime.handleSelfVoiceDisconnected(any()) }
    }

    @Test
    fun `Given the bot joins a voice channel When the event arrives Then ignore it`() {
        val joinedChannel: AudioChannelUnion = mockk()

        listener.onGuildVoiceUpdate(eventOf(memberId = SELF_USER_ID, joinedChannel = joinedChannel))

        verify(exactly = 0) { runtime.handleSelfVoiceDisconnected(any()) }
    }

    @Test
    fun `Given the runtime rejects the self disconnect When the event arrives Then the listener stays alive`() {
        every { runtime.handleSelfVoiceDisconnected(guild) } throws IllegalStateException("player failure")

        assertDoesNotThrow {
            listener.onGuildVoiceUpdate(eventOf(memberId = SELF_USER_ID, joinedChannel = null))
        }

        verify(exactly = 1) { runtime.handleSelfVoiceDisconnected(guild) }
    }

    private fun eventOf(
        memberId: Long,
        joinedChannel: AudioChannelUnion?,
        leftChannel: AudioChannelUnion? = null,
    ): GuildVoiceUpdateEvent {
        val event: GuildVoiceUpdateEvent = mockk()
        val member: Member = mockk()
        every { member.idLong } returns memberId
        every { event.member } returns member
        every { event.jda } returns jda
        every { event.channelJoined } returns joinedChannel
        every { event.channelLeft } returns leftChannel
        every { event.guild } returns guild
        return event
    }

    private companion object {
        private const val SELF_USER_ID = 100L
        private const val OTHER_USER_ID = 200L
        private const val GUILD_ID = 42L
    }
}
