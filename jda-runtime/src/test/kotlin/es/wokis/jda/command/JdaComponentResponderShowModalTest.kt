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
 * [JdaComponentResponder.showModal] consumes the interaction: one modal reply, and neither a defer
 * nor an edit may follow it.
 */
class JdaComponentResponderShowModalTest {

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
    fun `Given a fresh click When showing a modal Then reply once with the mapped modal`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaComponentResponder(delegate)

        responder.showModal(modal)

        assertEquals(listOf("modal:radio_list_goto::5"), delegate.operations)
    }

    @Test
    fun `Given a shown modal When deferring or editing Then reject both without another call`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaComponentResponder(delegate)
        responder.showModal(modal)

        val deferError = assertFailsWith<IllegalStateException> { responder.deferEdit() }
        val editError = assertFailsWith<IllegalStateException> { responder.edit(view) }

        assertEquals("The interaction has already shown a modal", deferError.message)
        assertEquals("The interaction has already shown a modal", editError.message)
        assertEquals(listOf("modal:radio_list_goto::5"), delegate.operations)
    }

    @Test
    fun `Given a shown modal When showing another Then reject it without a second reply`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaComponentResponder(delegate)
        responder.showModal(modal)

        val error = assertFailsWith<IllegalStateException> { responder.showModal(modal) }

        assertEquals("The interaction has already shown a modal", error.message)
        assertEquals(listOf("modal:radio_list_goto::5"), delegate.operations)
    }

    @Test
    fun `Given a deferred click When showing a modal Then reject it without a reply`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaComponentResponder(delegate)
        responder.deferEdit()

        val error = assertFailsWith<IllegalStateException> { responder.showModal(modal) }

        assertEquals("The interaction has already been deferred", error.message)
        assertEquals(listOf("defer"), delegate.operations)
    }

    @Test
    fun `Given an edited click When showing a modal Then reject it without a reply`() = runTest {
        val delegate = RecordingModalDelegate()
        val responder = JdaComponentResponder(delegate)
        responder.edit(view)

        val error = assertFailsWith<IllegalStateException> { responder.showModal(modal) }

        assertEquals("The interaction has already been edited", error.message)
        assertEquals(listOf("edit-message"), delegate.operations)
    }

    @Test
    fun `Given a rejected modal reply When showing it again Then retry and consume the interaction`() = runTest {
        val delegate = RecordingModalDelegate().also {
            it.failNextModal(IllegalStateException("modal rejected"))
        }
        val responder = JdaComponentResponder(delegate)

        assertFailsWith<IllegalStateException> { responder.showModal(modal) }
        responder.showModal(modal)

        assertEquals(listOf("modal:radio_list_goto::5", "modal:radio_list_goto::5"), delegate.operations)
        assertFailsWith<IllegalStateException> { responder.edit(view) }
    }

    /** Records the gateway operations and can fail the next modal reply once. */
    private class RecordingModalDelegate : ComponentResponseDelegate {
        val operations = mutableListOf<String>()
        private var modalFailure: Throwable? = null

        fun failNextModal(error: Throwable) {
            modalFailure = error
        }

        override suspend fun deferEdit() {
            operations += "defer"
        }

        override suspend fun editMessage(view: MessageView) {
            operations += "edit-message"
        }

        override suspend fun editOriginal(view: MessageView) {
            operations += "edit-original"
        }

        override suspend fun replyModal(view: ModalView) {
            operations += "modal:${view.componentId.customId(view.payload)}"
            modalFailure?.let { failure ->
                modalFailure = null
                throw failure
            }
        }
    }
}
