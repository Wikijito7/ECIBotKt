package es.wokis.jda.player

import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.locale.SetGuildLocaleUseCase
import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog
import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.model.PlayerSnapshot
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * Locale parity: the player runtime shares one [GuildLocalizationService] with the command layer, so
 * a guild locale change reaches player announcements on the next render, with no restart.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JdaPlayerRuntimeLocaleTest {

    @Test
    fun `Given one shared locale repository When the guild locale changes Then the player view follows without a restart`() =
        runTest {
            val repository = MutableLocaleRepository()
            val localizationService = GuildLocalizationService(
                getGuildLocaleUseCase = GetGuildLocaleUseCase(repository),
                catalog = LocalizationCatalog.load(),
            )
            val engine: PlayerEngine = mockk {
                every { events } returns emptyFlow()
                every { snapshot() } returns PlayerSnapshot()
                justRun { close() }
            }
            val factory: PlayerEngineFactory = mockk {
                every { create() } returns engine
                justRun { close() }
            }
            mockkObject(PlayerEngines)
            every { PlayerEngines.factory(any()) } returns factory
            val jdaMock: JDA = mockk()
            val guild: Guild = mockk {
                every { idLong } returns GUILD_ID
                every { name } returns "Jungle"
                every { jda } returns jdaMock
            }
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val runtime = JdaPlayerRuntime(
                scope = scope,
                serialDispatcherFactory = { UnconfinedTestDispatcher(testScheduler) },
                localizationService = localizationService,
            )
            try {
                val coordinator = runtime.messagesFor(guild)
                val before = coordinator.playerView(guildLocale = null)

                SetGuildLocaleUseCase(repository)(GuildId(GUILD_ID.toULong()), LocaleCode("es-ES"))
                val after = coordinator.playerView(guildLocale = null)

                assertEquals("Jungle Player", before.embed?.title)
                assertEquals("Currently, there are no tracks queued", before.embed?.description)
                assertEquals("Reproductor de Jungle", after.embed?.title)
                assertEquals("Actualmente, no hay nada en la cola", after.embed?.description)
            } finally {
                runtime.shutdown()
                scope.cancel()
                unmockkObject(PlayerEngines)
            }
        }

    private class MutableLocaleRepository : LocaleRepository {

        private val locales = mutableMapOf<GuildId, LocaleCode>()

        override suspend fun getGuildLocale(guildId: GuildId): LocaleCode? = locales[guildId]

        override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) {
            locales[guildId] = locale
        }

        override suspend fun removeGuildLocale(guildId: GuildId) {
            locales.remove(guildId)
        }

        override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = locales.toMap()
    }

    private companion object {
        private const val GUILD_ID = 42L
    }
}
