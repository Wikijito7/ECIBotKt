package es.wokis.player.engine

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.lang.reflect.Field
import java.nio.charset.StandardCharsets

/**
 * Captures slf4j-simple output by swapping the binding's output choice.
 *
 * The binding caches the target stream when it is initialised, so replacing [System.err] after the
 * first logger exists would not be observed. The previous choice is restored on [close].
 */
internal class SimpleLoggerCapture : AutoCloseable {
    private val bytes = ByteArrayOutputStream()
    private val stream = PrintStream(bytes, true, StandardCharsets.UTF_8)
    private val config: Any
    private val outputChoiceField: Field
    private val previousChoice: Any?

    init {
        val configField = Class.forName(SIMPLE_LOGGER_CLASS)
            .getDeclaredField(CONFIG_FIELD)
            .apply { isAccessible = true }
        config = requireNotNull(configField.get(null))
        outputChoiceField = config.javaClass
            .getDeclaredField(OUTPUT_CHOICE_FIELD)
            .apply { isAccessible = true }
        previousChoice = outputChoiceField.get(config)
        outputChoiceField.set(config, newOutputChoice())
    }

    val text: String
        get() {
            stream.flush()
            return bytes.toString(StandardCharsets.UTF_8)
        }

    override fun close() {
        outputChoiceField.set(config, previousChoice)
    }

    private fun newOutputChoice(): Any = Class.forName(OUTPUT_CHOICE_CLASS)
        .getDeclaredConstructor(PrintStream::class.java)
        .apply { isAccessible = true }
        .newInstance(stream)

    private companion object {
        private const val SIMPLE_LOGGER_CLASS = "org.slf4j.simple.SimpleLogger"
        private const val OUTPUT_CHOICE_CLASS = "org.slf4j.simple.OutputChoice"
        private const val CONFIG_FIELD = "CONFIG_PARAMS"
        private const val OUTPUT_CHOICE_FIELD = "outputChoice"
    }
}
