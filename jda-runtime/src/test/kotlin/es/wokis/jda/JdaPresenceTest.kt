package es.wokis.jda

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.OnlineStatus
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.managers.Presence
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * Kord-parity presence contract: production publishes `Online` with `~bip-bop`, debug switches the
 * session to `Idle` with `~debug mode on`, and a rejected presence update never takes the session
 * down.
 */
class JdaPresenceTest {

    private val presence: Presence = mockk()
    private val client: JDA = mockk()

    init {
        every { client.presence } returns presence
    }

    @Test
    fun `Given production mode When the presence is applied Then publish online with the default activity`() {
        val statuses = mutableListOf<OnlineStatus>()
        val activities = mutableListOf<Activity>()
        every { presence.setPresence(any<OnlineStatus>(), any<Activity>()) } answers {
            statuses += firstArg<OnlineStatus>()
            activities += secondArg<Activity>()
        }

        applyPresence(client, debug = false)

        assertEquals(listOf(OnlineStatus.ONLINE), statuses)
        val activity = activities.single()
        assertEquals("~bip-bop", activity.name)
        assertEquals(Activity.ActivityType.PLAYING, activity.type, "the default activity must render as Playing")
        verify(exactly = 1) { presence.setPresence(any<OnlineStatus>(), any<Activity>()) }
    }

    @Test
    fun `Given debug mode When the presence is applied Then publish idle with the debug activity`() {
        val statuses = mutableListOf<OnlineStatus>()
        val activities = mutableListOf<Activity>()
        every { presence.setPresence(any<OnlineStatus>(), any<Activity>()) } answers {
            statuses += firstArg<OnlineStatus>()
            activities += secondArg<Activity>()
        }

        applyPresence(client, debug = true)

        assertEquals(listOf(OnlineStatus.IDLE), statuses)
        val activity = activities.single()
        assertEquals("~debug mode on", activity.name)
        assertEquals(Activity.ActivityType.PLAYING, activity.type, "the debug activity must render as Playing")
    }

    @Test
    fun `Given a rejected presence update When applied Then the failure is contained and the session survives`() {
        every {
            presence.setPresence(any<OnlineStatus>(), any<Activity>())
        } throws IllegalStateException("gateway rejected the presence")
        every { presence.status } returns OnlineStatus.ONLINE
        every { presence.isIdle } returns false

        assertDoesNotThrow { applyPresence(client, debug = false) }

        verify(exactly = 1) { presence.setPresence(any<OnlineStatus>(), any<Activity>()) }
        assertEquals(OnlineStatus.ONLINE, presence.status, "a rejection must not change the live session state")
        assertFalse(presence.isIdle, "a rejected presence must not leave the session idle")
    }
}
