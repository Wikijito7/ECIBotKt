package es.wokis.jda.player

import es.wokis.commands.player.PlayerMessageCoordinator
import es.wokis.domain.locale.GetGuildLocaleUseCase
import es.wokis.domain.model.GuildId
import es.wokis.localization.GuildLocalizationService
import es.wokis.player.engine.PlayerEngine
import es.wokis.player.engine.PlayerEngineFactory
import es.wokis.player.engine.PlayerEngines
import es.wokis.player.engine.config.PlayerSourcesConfig
import es.wokis.player.message.PlayerMessageViewFactory
import es.wokis.repositories.locale.LocalJsonLocaleRepository
import es.wokis.repositories.locale.LocaleJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = LoggerFactory.getLogger(JdaPlayerRuntime::class.java)

/**
 * Budget for the deferred decision on a self voice leave that still reports a live owned session:
 * JDA detaches the audio connection when the voice socket closes, unordered against the gateway
 * event, so a genuine kick can look live at dispatch. The leave is decided by polling whether the
 * session is still reported, within this bound, instead of being swallowed or applied immediately.
 */
private const val SELF_LEAVE_RECHECK_INTERVAL_MILLIS = 100L

/** Number of polls in the recheck budget above (3 x 100ms, ~300ms total). */
private const val SELF_LEAVE_RECHECK_ATTEMPTS = 3

/**
 * Manual composition root for the isolated JDA player: one lazily created [PlayerEngine], one
 * long-lived [JdaGuildPlayerVoiceAdapter] and one [PlayerMessageCoordinator] per guild.
 *
 * Production passes the same [GuildLocalizationService] instance the command layer uses, so
 * `/locale set` is visible to player announcements without a restart.
 */
internal class JdaPlayerRuntime(
    private val sources: PlayerSourcesConfig = PlayerSourcesConfig(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val serialDispatcherFactory: () -> CoroutineDispatcher = {
        Dispatchers.Default.limitedParallelism(1)
    },
    private val localizationService: GuildLocalizationService = GuildLocalizationService(
        getGuildLocaleUseCase = GetGuildLocaleUseCase(LocalJsonLocaleRepository(LocaleJson.json)),
    ),
) : AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val shutdownComplete = AtomicBoolean(false)
    private val lock = Any()
    private val factory: Lazy<PlayerEngineFactory> = lazy { PlayerEngines.factory(sources) }
    private val engines = ConcurrentHashMap<Long, PlayerEngine>()
    private val adapters = ConcurrentHashMap<Long, JdaGuildPlayerVoiceAdapter>()
    private val coordinators = ConcurrentHashMap<Long, PlayerMessageCoordinator>()
    private val viewFactory: PlayerMessageViewFactory by lazy { PlayerMessageViewFactory(localizationService) }

    fun engineFor(guild: Guild): PlayerEngine = synchronized(lock) {
        check(!closed.get()) { "The JDA player runtime is closed" }
        engines.computeIfAbsent(guild.idLong) { factory.value.create() }
    }

    fun voiceAdapterFor(guild: Guild): JdaGuildPlayerVoiceAdapter = synchronized(lock) {
        check(!closed.get()) { "The JDA player runtime is closed" }
        adapters.computeIfAbsent(guild.idLong) {
            JdaGuildPlayerVoiceAdapter(
                guild = guild,
                engine = engineFor(guild),
                scope = scope,
                serialDispatcher = serialDispatcherFactory(),
                guildId = guild.idLong,
            )
        }
    }

    /**
     * One message coordinator per guild; it collects the adapter's event fan-out and owns `#player`.
     */
    fun messagesFor(guild: Guild): PlayerMessageCoordinator = synchronized(lock) {
        check(!closed.get()) { "The JDA player runtime is closed" }
        coordinators.computeIfAbsent(guild.idLong) {
            val guildEngine = engineFor(guild)
            PlayerMessageCoordinator(
                initialGuildId = GuildId(guild.idLong.toULong()),
                guildName = { guild.name },
                engine = guildEngine,
                eventsPort = JdaPlayerEventsPort(guild = guild, adapter = voiceAdapterFor(guild)),
                localizationService = localizationService,
                channelPort = JdaPlayerChannelPort(guild),
                messagePort = JdaPlayerMessagePort(guild.jda),
                voiceTargets = JdaPlayerVoiceTargetPort(guild.jda),
                viewFactory = viewFactory,
                scope = scope,
                onLeave = {
                    val adapter = voiceAdapterFor(guild)
                    if (!adapter.isReconnecting) {
                        guildEngine.stop()
                        adapter.disconnectIfIdle()
                    }
                },
            )
        }
    }

    suspend fun connect(guild: Guild, channel: VoiceChannel): Boolean =
        voiceAdapterFor(guild).connect(channel)

    suspend fun reconnect(guild: Guild, channel: VoiceChannel): JdaPlayerReconnectResult =
        voiceAdapterFor(guild).reconnect(channel)

    suspend fun disconnect(guild: Guild) {
        adapters[guild.idLong]?.disconnect()
    }

    /**
     * Kord parity for the bot's own `VoiceStateUpdateEvent`: an external leave (or being moved out
     * of the channel) stops the engine, which clears the track and queue and publishes `Stopped`, so
     * the coordinator refreshes the player embed. A leave this adapter requested (explicit
     * disconnect, reconnect close) or is still closing keeps the engine and its queue.
     *
     * JDA 6.7.0 drops only its queued connect request before dispatching this event; the audio
     * connection is detached when the voice socket closes, unordered against the gateway event, so
     * a genuine kick can still report a live owned session at dispatch. Such a leave is therefore
     * deferred and polled over a short bounded budget: still live when the budget expires means a
     * stale leave from a reconnect's old session; no longer reported at any check means a genuine
     * external leave. Failures
     * stay scoped to this guild.
     */
    fun handleSelfVoiceDisconnected(guild: Guild) {
        val guildId = guild.idLong
        val engine = engines[guildId] ?: return
        val adapter = adapters[guildId]
        // Our own close, including a reconnect's old session, must not stop the engine: that would
        // wipe the queue and tear down the session the reconnect just reopened.
        if (adapter?.consumeExpectedSelfLeave() == true) return
        if (adapter != null && adapter.hasLiveOwnedSession) {
            deferSelfLeaveRecheck(guildId, engine, adapter)
        } else {
            stopAfterExternalLeave(guildId, engine, adapter)
        }
    }

    /**
     * Provisionally defers a self voice leave that still reports a live owned session. The session
     * is polled on a short bounded budget: if it stops being reported at any check it was a genuine
     * external kick and the engine stops; still reported after the budget means the leave belonged
     * to a previous session and is ignored. The decision is taken once, at the first non-live check
     * or when the budget expires.
     */
    private fun deferSelfLeaveRecheck(
        guildId: Long,
        engine: PlayerEngine,
        adapter: JdaGuildPlayerVoiceAdapter,
    ) {
        val generationAtLeave = adapter.currentSessionGeneration
        LOG.info(
            "Deferring the self voice leave decision in guild {}; the owned voice session is " +
                "still reported at dispatch, rechecking shortly",
            guildId,
        )
        scope.launch {
            var attempt = 0
            var stillLive = true
            while (attempt < SELF_LEAVE_RECHECK_ATTEMPTS && stillLive) {
                delay(SELF_LEAVE_RECHECK_INTERVAL_MILLIS)
                stillLive = adapter.hasLiveOwnedSession
                attempt++
            }
            if (stillLive) {
                LOG.info(
                    "Ignoring the stale self voice leave in guild {}; the owned voice session is " +
                        "still live after the recheck budget (generation {} -> {})",
                    guildId,
                    generationAtLeave,
                    adapter.currentSessionGeneration,
                )
            } else {
                stopAfterExternalLeave(guildId, engine, adapter)
            }
        }
    }

    /** Stops the engine and closes the session after a genuine external self voice leave. */
    private fun stopAfterExternalLeave(
        guildId: Long,
        engine: PlayerEngine,
        adapter: JdaGuildPlayerVoiceAdapter?,
    ) {
        LOG.info("External voice leave in guild {}; stopping the player and closing the session", guildId)
        scope.launch {
            try {
                engine.stop()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LOG.warn("Could not stop the player after the bot left voice in guild {}", guildId, error)
            }
            try {
                adapter?.disconnect()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LOG.warn("Could not disconnect the player voice session in guild {}", guildId, error)
            }
        }
    }

    /** Full teardown: awaits adapters, then closes engines and the manager exactly once. */
    suspend fun shutdown() {
        val adaptersToClose: List<JdaGuildPlayerVoiceAdapter>
        val enginesToClose: List<PlayerEngine>
        val coordinatorsToClose: List<PlayerMessageCoordinator>
        synchronized(lock) {
            if (!shutdownComplete.compareAndSet(false, true)) return
            closed.set(true)
            adaptersToClose = adapters.values.toList().also { adapters.clear() }
            enginesToClose = engines.values.toList().also { engines.clear() }
            coordinatorsToClose = coordinators.values.toList().also { coordinators.clear() }
        }
        coordinatorsToClose.forEach { it.close() }
        val adapterFailure = captureFailures(adaptersToClose) { it.shutdown() }
        val engineFailure = captureFailures(enginesToClose) { it.close() }
        val factoryFailure = try {
            if (factory.isInitialized()) {
                factory.value.close()
            }
            null
        } catch (error: Throwable) {
            error
        } finally {
            scope.cancel()
        }
        val failures = listOfNotNull(adapterFailure, engineFailure, factoryFailure)
        if (failures.isNotEmpty()) {
            val first = failures.first()
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    /** Fast signal; use [shutdown] to await JDA and engine cleanup. */
    override fun close() {
        val adaptersToClose: List<JdaGuildPlayerVoiceAdapter>
        val enginesToClose: List<PlayerEngine>
        val coordinatorsToClose: List<PlayerMessageCoordinator>
        synchronized(lock) {
            closed.set(true)
            // Adapter references stay so a later shutdown() can still await the JDA disconnect.
            adaptersToClose = adapters.values.toList()
            enginesToClose = engines.values.toList().also { engines.clear() }
            coordinatorsToClose = coordinators.values.toList().also { coordinators.clear() }
        }
        coordinatorsToClose.forEach { it.close() }
        adaptersToClose.forEach { it.close() }
        enginesToClose.forEach { it.close() }
        if (factory.isInitialized()) {
            factory.value.close()
        }
        scope.cancel()
    }
}

/** Closes [targets] in order, returning the first failure with the later ones suppressed. */
private suspend fun <T> captureFailures(targets: List<T>, close: suspend (T) -> Unit): Throwable? {
    var failure: Throwable? = null
    targets.forEach { target ->
        try {
            close(target)
        } catch (error: Throwable) {
            val current = failure
            if (current == null) {
                failure = error
            } else {
                current.addSuppressed(error)
            }
        }
    }
    return failure
}
