/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import timber.log.Timber

/** Haven: the world relays of the user's apps, and what they did since Haven was started, however often they connected. */
@SingleIn(SessionScope::class)
@Inject
class WorldRelays(
    private val server: HttpWorldServer,
    private val consent: WorldRelayConsent,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
) {
    private val records = HashMap<String, RelayRecord>()

    /** One thread at a time, for all of them. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)

    private fun recordOf(appId: String): RelayRecord = synchronized(records) { records.getOrPut(appId) { RelayRecord() } }

    internal fun log(appId: String): List<RelayLogEntry> = recordOf(appId).log

    /** For the app's page, for as long as it's open. [post] is called in order, on a thread of the relay's. */
    internal fun host(
        appId: String,
        appName: String,
        origin: String,
        ask: suspend (RelayQuestion) -> RelayAnswer?,
        post: (RelayMessage) -> Unit,
    ): WorldRelayHost {
        // Not a child of the session's: it ends with the page, and the session's end is followed
        lateinit var host: WorldRelayHost
        val failures = CoroutineExceptionHandler { _, e ->
            Timber.w("World relay: failed (${e.javaClass.simpleName})")
            host.fail()
        }
        val scope = CoroutineScope(dispatcher + SupervisorJob(sessionScope.coroutineContext.job) + failures)
        val place = WorldSync.Place(WorldRooms(server.userId))
        host = WorldRelayHost(
            appName = appName,
            consent = object : RelayConsents {
                override fun get() = consent.get(appId, origin)
                override fun set(value: RelayConsent?) = consent.set(appId, origin, value)
            },
            record = recordOf(appId),
            scope = scope,
            ask = ask,
            post = post,
            connect = { connectionScope, onAsk, push ->
                lateinit var relay: WorldRelay
                val sync = WorldSync(server, place) { relay.onChanges(it) }
                relay = WorldRelay(
                    server = server,
                    rooms = place.rooms,
                    record = recordOf(appId),
                    appName = appName,
                    scope = connectionScope,
                    lastingScope = sessionScope,
                    ask = onAsk,
                    push = push,
                    publicJoins = object : PublicJoins {
                        override val skipped get() = consent.skipsPublicJoins(appId)
                        override fun skip() = consent.setSkipsPublicJoins(appId, true)
                    },
                    awaitStarted = sync::awaitStarted,
                    onFollow = sync::poke,
                )
                sync.start(connectionScope)
                relay
            },
        )
        scope.launch { consent.changes.collect { host.onConsentChanged() } }
        return host
    }
}

internal interface RelayConsents {
    fun get(): RelayConsent?

    fun set(value: RelayConsent?)
}

/** What the app's page is told. */
internal sealed interface RelayMessage {
    data object Asking : RelayMessage

    data object Refused : RelayMessage

    data class Connected(val connection: Int) : RelayMessage

    /** For the app: an answer, or something it didn't ask for. */
    class ForApp(val connection: Int, val message: JsonObject, val media: Media? = null) : RelayMessage
}

internal const val RELAY_VERSION = 1

/** After this many refusals in a row, questions stop for a while. */
private const val REFUSALS = 3
private const val REFUSED_FOR_MS = 60_000L

/** Connecting more often than this doesn't count. */
private const val HELLO_EVERY_MS = 2000L

/**
 * Connects a world relay to the app's frame, as Haven Desktop's worldRelay/host.ts. The page the frame is in has checked that
 * the app's hello came from that very frame, on the site that's bundled with Haven (see WorldRelayBridge). The app says hello
 * once it has loaded, and the connection lasts until anything else loads in the frame.
 */
internal class WorldRelayHost(
    private val appName: String,
    private val consent: RelayConsents,
    private val record: RelayRecord,
    private val scope: CoroutineScope,
    private val ask: suspend (RelayQuestion) -> RelayAnswer?,
    private val post: (RelayMessage) -> Unit,
    private val connect: (CoroutineScope, suspend (RelayQuestion) -> RelayAnswer?, (JsonObject) -> Unit) -> WorldRelay,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Connection(val id: Int, val relay: WorldRelay, val scope: CoroutineScope)

    private var connection: Connection? = null
    private var connections = 0
    private var asking = false

    /** The user said "Not now": not asked again until the app is opened again. */
    private var declined = false
    private var lastHello: Long? = null
    private var retry: Job? = null

    fun hello(version: Int?, host: String) {
        scope.launch { onHello(version, host) }
    }

    /** Whatever loads in the frame after it connected isn't what was connected, wherever its port went. */
    fun frameLoaded() {
        scope.launch {
            if (connection != null) {
                disconnect()
                // Should that be the same page after all, it isn't left waiting: it starts over
                post(RelayMessage.Refused)
            }
        }
    }

    /** Something went wrong, or the app sent more than can be kept up with: the connection ends. */
    fun fail() {
        scope.launch {
            if (connection == null) return@launch
            disconnect()
            post(RelayMessage.Refused)
        }
    }

    fun request(connectionId: Int, id: JsonPrimitive, action: String, params: JsonObject, data: RelayData?) {
        scope.launch {
            val current = connection?.takeIf { it.id == connectionId } ?: return@launch
            current.scope.launch {
                val answer = try {
                    val result = current.relay.run(action, params, data)
                    RelayMessage.ForApp(
                        connectionId,
                        buildJsonObject {
                            put("id", id)
                            put("result", result.json)
                        },
                        result.media,
                    )
                } catch (e: RelayException) {
                    RelayMessage.ForApp(
                        connectionId,
                        buildJsonObject {
                            put("id", id)
                            put(
                                "error",
                                buildJsonObject {
                                    put("errcode", e.errcode)
                                    put("error", e.message.orEmpty())
                                    put("status", e.status)
                                }
                            )
                        },
                    )
                }
                if (connection === current) post(answer)
            }
        }
    }

    /** The page has gone. */
    fun stop() {
        scope.launch {
            disconnect()
            scope.cancel()
        }
    }

    fun onConsentChanged() {
        if (connection != null && consent.get() != RelayConsent.Allowed) {
            disconnect()
            post(RelayMessage.Refused)
        }
    }

    private fun disconnect() {
        val current = connection ?: return
        connection = null
        current.relay.stop()
        current.scope.cancel()
    }

    private suspend fun onHello(version: Int?, host: String) {
        if (version != RELAY_VERSION) {
            post(RelayMessage.Refused)
            return
        }
        if (asking) return
        // Too soon: later, as the page may just have been loaded again
        val wait = lastHello?.let { it + HELLO_EVERY_MS - now() } ?: 0
        if (wait > 0) {
            retry?.cancel()
            retry = scope.launch {
                delay(wait)
                onHello(version, host)
            }
            return
        }
        lastHello = now()
        var answer = consent.get()
        if (answer == null && !declined) answer = askConsent(host)
        if (answer == RelayConsent.Allowed) connect() else post(RelayMessage.Refused)
    }

    private suspend fun askConsent(host: String): RelayConsent? {
        asking = true
        // So the app knows there's an answer to wait for
        post(RelayMessage.Asking)
        try {
            val answer = ask(
                RelayQuestion(
                    title = "Let $appName act as you in worlds?",
                    message = "$appName ($host) would use your account without signing in:\n\n" +
                        "• see your 3D worlds, who's in them, and your block list\n" +
                        "• chat and join calls in the world you're in, and leave worlds\n" +
                        "• ask you before anything else\n\n" +
                        "It doesn't see your other rooms, direct messages or encryption keys, and never gets your access token. You can turn it off in " +
                        "Settings > Apps.",
                    confirmLabel = "Allow",
                    cancelLabel = "Not now",
                    rememberLabel = "Don't ask again",
                )
            )
            val yes = answer?.confirmed == true
            declined = !yes
            return when {
                yes -> RelayConsent.Allowed.also { consent.set(it) }
                answer?.remember == true -> RelayConsent.Denied.also { consent.set(it) }
                else -> null
            }
        } finally {
            asking = false
        }
    }

    private fun connect() {
        disconnect()
        val id = ++connections
        val connectionScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        val relay = connect(connectionScope, { askLimited(id, it) }) { update -> push(id, update) }
        connection = Connection(id, relay, connectionScope)
        post(RelayMessage.Connected(id))
    }

    private fun push(id: Int, update: JsonObject) {
        if (connection?.id == id) post(RelayMessage.ForApp(id, buildJsonObject { put("update", update) }))
    }

    /** One question at a time, and none for a while after too many were refused. */
    private suspend fun askLimited(id: Int, question: RelayQuestion): RelayAnswer? {
        if (record.refusals >= REFUSALS && now() - record.refusedAt < REFUSED_FOR_MS) return null
        if (record.asking) throw RelayException("M_LIMIT_EXCEEDED", "Another question is open", 429)
        record.asking = true
        push(id, buildJsonObject { put("kind", "question") })
        try {
            val answer = ask(question)
            if (answer?.confirmed == true) {
                record.refusals = 0
            } else {
                record.refusals++
                record.refusedAt = now()
            }
            return answer
        } finally {
            record.asking = false
        }
    }
}
