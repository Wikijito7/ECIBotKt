package es.wokis.jda

import es.wokis.jda.message.JdaChatMessageListener
import es.wokis.services.config.Config
import es.wokis.services.config.DatabaseConfig
import es.wokis.services.config.DeezerConfig
import es.wokis.services.config.HuggingChatConfig
import es.wokis.services.config.KokoroConfig
import es.wokis.services.config.SpotifyConfig
import es.wokis.services.config.TidalConfig
import es.wokis.services.config.YouTubeConfig
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.audio.AudioModuleConfig
import net.dv8tion.jda.api.entities.SelfUser
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.requests.restaction.CommandListUpdateAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.function.Consumer

class JdaChatMessageListenerWiringTest {

    private val config = JdaRuntimeConfig.fromConfig(sharedConfig())

    @Test
    fun `Given a boot When listeners are registered Then the chat listener is added before awaitReady`() {
        // Given
        val fixture = WiringFixture(config)

        // When
        val exitCode = fixture.run()

        // Then
        assertEquals(0, exitCode)
        assertTrue(
            fixture.listeners.any { it is JdaChatMessageListener },
            "the chat message listener must be registered on the gateway client",
        )
        val chatIndex = fixture.events.indexOf("listener:JdaChatMessageListener")
        assertTrue(chatIndex >= 0, "the chat listener registration was not observed")
        assertTrue(
            chatIndex < fixture.events.indexOf("ready"),
            "the chat listener must be registered before awaitReady so no message is lost",
        )
        assertTrue(
            fixture.events.takeWhile { it != "ready" }.all { it.startsWith("listener:") },
            "every listener must be registered before the client becomes ready",
        )
    }

    @Test
    fun `Given a chat listener When production cleanup steps are built Then it closes before the shutdown hook`() {
        // Given
        val events = mutableListOf<String>()
        val listener = AutoCloseable { events += "chat-message-listener" }
        val hook = Thread({ }, "test-shutdown-hook")

        // When
        val steps = defaultBootstrapCleanupSteps(
            BootstrapCleanupTargets(
                jda = null,
                router = null,
                shutdownHook = hook,
                chatMessageListener = listener,
            ),
        )
        steps.first().run()

        // Then
        assertEquals(listOf("chat-message-listener", "shutdown-hook"), steps.map { it.name })
        assertEquals(listOf("chat-message-listener"), events)
    }

    private fun sharedConfig(): Config = Config(
        discordBotToken = "fake-token",
        debug = false,
        database = DatabaseConfig(false, "db_user", "db_password", "db_name"),
        youtube = YouTubeConfig(false, null, null, null, null, null),
        huggingChat = HuggingChatConfig(false, "hugging_user", "hugging_password"),
        deezer = DeezerConfig(false, "", ""),
        spotify = SpotifyConfig(false, "", "", ""),
        tidal = TidalConfig(false, "ES", ""),
        kokoro = KokoroConfig("", "", 1.0f, ""),
    )

    private class WiringFixture(private val config: JdaRuntimeConfig) {
        val events = mutableListOf<String>()
        val listeners = mutableListOf<Any>()
        private val jda: JDA = mockk()
        private val runtime: Runtime = mockk()

        init {
            val selfUser: SelfUser = mockk()
            every { selfUser.name } returns "Fixture Bot"
            every { jda.selfUser } returns selfUser
            every { jda.addEventListener(*anyVararg()) } answers {
                invocation.args.forEach { argument ->
                    if (argument is Array<*>) {
                        argument.filterNotNull().forEach(::record)
                    } else if (argument != null) {
                        record(argument)
                    }
                }
            }
            every { jda.awaitReady() } answers {
                events += "ready"
                jda
            }
            every { jda.awaitShutdown() } returns true
            every { jda.guilds } returns emptyList()
            val globalAction: CommandListUpdateAction = mockk()
            every { jda.updateCommands() } returns globalAction
            every { globalAction.addCommands(any<Collection<CommandData>>()) } returns globalAction
            every { globalAction.queue(any(), any()) } answers {
                firstArg<Consumer<List<Command>?>>().accept(emptyList())
            }
        }

        fun run(): Int {
            mockkStatic(Runtime::class)
            try {
                every { Runtime.getRuntime() } returns runtime
                every { runtime.addShutdownHook(any()) } just Runs
                return runBootstrap(
                    config = config,
                    davePreflight = DavePreflight { AudioModuleConfig() },
                    clientFactory = JdaClientFactory { _, _ -> jda },
                    cleanupStepsFactory = { targets ->
                        targets.chatMessageListener?.let { listener ->
                            listOf(BootstrapCleanupStep("chat-message-listener") { listener.close() })
                        } ?: emptyList()
                    },
                )
            } finally {
                unmockkStatic(Runtime::class)
            }
        }

        private fun record(listener: Any) {
            listeners += listener
            events += "listener:${listener.javaClass.simpleName}"
        }
    }
}
