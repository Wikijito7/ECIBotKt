package es.wokis.jda.command

import es.wokis.message.ComponentId
import es.wokis.message.EmbedView
import es.wokis.message.MessageView
import es.wokis.message.ModalView
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

/**
 * A modal submission runs on the shared responder state machine through the [JdaModalResponder]
 * alias: exactly one defer and one edit, and no way to open another modal.
 */
class JdaModalResponderTest {

    private val view = MessageView(embed = EmbedView(title = "Radio"))
    private val modal = ModalView(
        componentId = ComponentId.RADIO_LIST_GOTO,
        title = "Go to page",
        label = "Page",
        placeholder = "1-5",
        maxLength = 4,
        payload = "5",
    )

    @Test
    fun `Given a modal submission When deferring then editing Then one defer and one original edit reach the gateway`() =
        runTest {
            val delegate = RecordingModalDelegate()
            val responder = JdaModalResponder(delegate)

            responder.deferEdit()
            responder.edit(view)

            assertEquals(listOf("defer", "edit-original"), delegate.operations)
        }

    @Test
    fun `Given a deferred modal submission When deferring and editing again Then reject both without another call`() =
        runTest {
            val delegate = RecordingModalDelegate()
            val responder = JdaModalResponder(delegate)
            responder.deferEdit()
            responder.edit(view)

            val deferError = assertFailsWith<IllegalStateException> { responder.deferEdit() }
            val editError = assertFailsWith<IllegalStateException> { responder.edit(view) }

            assertEquals("The interaction has already been deferred", deferError.message)
            assertEquals("The interaction has already been edited", editError.message)
            assertEquals(listOf("defer", "edit-original"), delegate.operations)
        }

    @Test
    fun `Given a fresh modal submission When editing without deferring Then edit the submitted message`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaModalResponder(delegate)

        responder.edit(view)

        assertEquals(listOf("edit-message"), delegate.operations)
    }

    @Test
    fun `Given an edited modal submission When deferring Then reject the obsolete defer`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaModalResponder(delegate)
        responder.edit(view)

        val error = assertFailsWith<IllegalStateException> { responder.deferEdit() }

        assertEquals("The interaction has already been edited", error.message)
        assertEquals(listOf("edit-message"), delegate.operations)
    }

    @Test
    fun `Given a modal submission When showing a modal Then reject it without reaching the gateway`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaModalResponder(delegate)

        val error = assertFailsWith<IllegalStateException> { responder.showModal(modal) }

        assertEquals("A modal submission cannot open another modal", error.message)
        assertEquals(emptyList<String>(), delegate.operations)
    }

    /** Records the edit-only gateway operations; the shared default rejects every modal reply. */
    private class RecordingModalDelegate : ComponentResponseDelegate {
        val operations = mutableListOf<String>()

        override suspend fun deferEdit() {
            operations += "defer"
        }

        override suspend fun editMessage(view: MessageView) {
            operations += "edit-message"
        }

        override suspend fun editOriginal(view: MessageView) {
            operations += "edit-original"
        }
    }
}
