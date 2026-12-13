package es.wokis.jda.player

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.lang.reflect.Field
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

/**
 * The startup probe is best-effort: an unreachable endpoint is reported once and never fails the
 * boot, while a reachable endpoint stays silent. slf4j-simple caches the target stream when it is
 * initialised, so the capture swaps its output choice instead of only replacing [System.err].
 */
class KokoroStartupProbeTest {

    private lateinit var capture: LogCapture

    @BeforeEach
    fun captureLogs() {
        capture = LogCapture()
    }

    @AfterEach
    fun restoreLogs() {
        capture.close()
    }

    @Test
    fun `Given an unreachable endpoint When probing Then log it once and return without throwing`() {
        probeKokoroStartup(UNREACHABLE_ENDPOINT)

        assertEquals(1, capture.count(UNREACHABLE_MARKER), capture.text)
        assertTrue(capture.text.contains("ConnectException"), capture.text)
    }

    @Test
    fun `Given a reachable endpoint When probing Then stay silent`() {
        ServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress()).use { server ->
            probeKokoroStartup("http://127.0.0.1:${server.localPort}")

            assertFalse(capture.text.contains(UNREACHABLE_MARKER), capture.text)
            assertTrue(capture.text.isBlank(), "A reachable endpoint must not log: ${capture.text}")
        }
    }

    @Test
    fun `Given a blank endpoint When probing Then skip the probe without logging`() {
        probeKokoroStartup("   ")

        assertTrue(capture.text.isBlank(), "A blank endpoint must not log: ${capture.text}")
    }

    private class LogCapture : AutoCloseable {
        private val bytes = ByteArrayOutputStream()
        private val stream = PrintStream(bytes, true, StandardCharsets.UTF_8)
        private val configField: Field = Class.forName(SIMPLE_LOGGER_CLASS)
            .getDeclaredField(CONFIG_FIELD)
            .apply { isAccessible = true }
        private val config: Any = requireNotNull(configField.get(null))
        private val outputChoiceField: Field = config.javaClass
            .getDeclaredField(OUTPUT_CHOICE_FIELD)
            .apply { isAccessible = true }
        private val previousChoice: Any? = outputChoiceField.get(config)

        init {
            outputChoiceField.set(config, newOutputChoice())
        }

        val text: String
            get() {
                stream.flush()
                return bytes.toString(StandardCharsets.UTF_8)
            }

        fun count(marker: String): Int = Regex(Regex.escape(marker)).findAll(text).count()

        override fun close() {
            outputChoiceField.set(config, previousChoice)
        }

        private fun newOutputChoice(): Any {
            val outputChoiceClass = Class.forName(OUTPUT_CHOICE_CLASS)
            return outputChoiceClass
                .getDeclaredConstructor(PrintStream::class.java)
                .apply { isAccessible = true }
                .newInstance(stream)
        }
    }

    private companion object {
        private const val UNREACHABLE_ENDPOINT = "http://127.0.0.1:1"
        private const val UNREACHABLE_MARKER = "Kokoro TTS endpoint is unreachable at startup"
        private const val BACKLOG = 1
        private const val SIMPLE_LOGGER_CLASS = "org.slf4j.simple.SimpleLogger"
        private const val OUTPUT_CHOICE_CLASS = "org.slf4j.simple.OutputChoice"
        private const val CONFIG_FIELD = "CONFIG_PARAMS"
        private const val OUTPUT_CHOICE_FIELD = "outputChoice"
    }
}
