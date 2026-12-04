package es.wokis.chat

import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.locale.LocaleCode
import es.wokis.domain.locale.LocaleRepository
import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import es.wokis.localization.LocalizationCatalog

internal val CHAT_LINK_GUILD_ID = GuildId(123uL)
internal const val FIXED_LINK_MENTION = "manolete"

private const val FIXED_UP_LINK_KEY = "fixed_up_link"
private const val SPANISH_FIXED_UP_LINK = "Post enviado por %s con el enlace arreglado:\n%s"

/**
 * Processor wired with the real legacy `fixed_up_link` template and an always-Spanish repository,
 * so the assertions reproduce the Kord `MessageProcessorServiceTest` expectations 1:1.
 */
internal fun chatLinkProcessor(): ChatLinkProcessor = ChatLinkProcessor(
    GuildLocalizationService(
        getGuildLocaleUseCase = GetGuildLocaleUseCase(SpanishLocaleRepository),
        catalog = LocalizationCatalog.of(
            mapOf(FIXED_UP_LINK_KEY to mapOf(LocaleCode("es-ES") to SPANISH_FIXED_UP_LINK)),
        ),
    ),
)

internal fun expectedFixedUpLink(fixed: String): String =
    SPANISH_FIXED_UP_LINK.format(FIXED_LINK_MENTION, fixed)

private object SpanishLocaleRepository : LocaleRepository {
    override suspend fun getGuildLocale(guildId: GuildId): LocaleCode = LocaleCode("es-ES")

    override suspend fun setGuildLocale(guildId: GuildId, locale: LocaleCode) =
        error("ChatLinkProcessor must not persist a locale")

    override suspend fun removeGuildLocale(guildId: GuildId) =
        error("ChatLinkProcessor must not remove a locale")

    override suspend fun getAllGuildLocales(): Map<GuildId, LocaleCode> = emptyMap()
}
