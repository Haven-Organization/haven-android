/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import io.element.android.libraries.matrix.api.widget.MatrixWidgetDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/**
 * Haven: the widget API for a widget app without a room. The SDK's own needs one. The widget has no room at all: it's
 * given nothing of any room's, and can't send anywhere. Asking to is what [onRoomNeeded] is told of.
 */
class RoomlessWidgetDriver(
    override val id: String,
    /** Whether to start once the widget's page has loaded, rather than when it says it's ready. */
    private val startOnLoad: Boolean,
    /** The user's OpenID token for the widget, or null when they said no. */
    private val requestOpenId: suspend () -> JSONObject?,
    /** The widget asked to read or send a room's events: the first time of this run. */
    private val onRoomNeeded: () -> Unit,
) : MatrixWidgetDriver {
    private val outgoing = Channel<String>(Channel.UNLIMITED)
    override val incomingMessages: Flow<String> = outgoing.receiveAsFlow()

    private val incoming = Channel<JSONObject>(Channel.UNLIMITED)
    private val nextId = AtomicInteger(1)
    private val waiting = HashMap<String, CompletableDeferred<JSONObject>>()
    private val started = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val askedForRoom = AtomicBoolean(false)
    private var requested = JSONArray()

    override suspend fun run() {
        if (!running.compareAndSet(false, true)) return
        coroutineScope {
            for (message in incoming) {
                runCatching { handle(message) }.onFailure { Timber.w(it, "Couldn't answer a widget") }
            }
        }
    }

    override suspend fun send(message: String) {
        val json = runCatching { JSONObject(message) }.getOrNull() ?: return
        incoming.trySend(json)
    }

    /** The widget's page has loaded. */
    fun onLoaded() {
        if (startOnLoad) incoming.trySend(JSONObject().put("api", LOADED))
    }

    override fun close() {
        incoming.close()
        outgoing.close()
    }

    private fun CoroutineScope.handle(message: JSONObject) {
        when (message.optString("api")) {
            LOADED -> start()
            "toWidget" -> {
                val response = message.optJSONObject("response") ?: return
                synchronized(waiting) { waiting.remove(message.optString("requestId")) }?.complete(response)
            }
            "fromWidget" -> if (!message.has("response") && message.optString("widgetId") == id) answer(message)
        }
    }

    private fun CoroutineScope.start() {
        if (!started.compareAndSet(false, true)) return
        launch {
            val response = ask("capabilities", JSONObject()) ?: return@launch
            requested = response.optJSONArray("capabilities") ?: JSONArray()
            notifyCapabilities()
        }
    }

    private suspend fun notifyCapabilities() {
        // Letting it try with a room's events lets it ask for a room; there's nothing it could reach without one
        val approved = (0 until requested.length()).mapNotNull { requested.opt(it) as? String }.filter { it in OWN || ROOM_EVENTS.containsMatchIn(it) }
        ask("notify_capabilities", JSONObject().put("requested", requested).put("approved", JSONArray(approved)))
    }

    /** Sends the widget a request. Null when it doesn't answer. */
    private suspend fun ask(action: String, data: JSONObject): JSONObject? {
        val requestId = "haven-${nextId.getAndIncrement()}"
        val answer = CompletableDeferred<JSONObject>()
        synchronized(waiting) { waiting[requestId] = answer }
        outgoing.trySend(
            JSONObject().put("api", "toWidget").put("widgetId", id).put("requestId", requestId).put("action", action).put("data", data).toString()
        )
        return withTimeoutOrNull(10.seconds) { answer.await() }.also { synchronized(waiting) { waiting.remove(requestId) } }
    }

    private fun reply(request: JSONObject, response: JSONObject) {
        outgoing.trySend(JSONObject(request.toString()).put("response", response).toString())
    }

    private fun refuse(request: JSONObject, why: String) = reply(request, JSONObject().put("error", JSONObject().put("message", why)))

    private fun CoroutineScope.answer(request: JSONObject) {
        val data = request.optJSONObject("data") ?: JSONObject()
        when (val action = request.optString("action")) {
            "supported_api_versions" -> reply(request, JSONObject().put("supported_versions", JSONArray(VERSIONS)))
            "content_loaded" -> {
                reply(request, JSONObject())
                start()
            }
            "org.matrix.msc2974.request_capabilities" -> {
                val more = data.optJSONArray("capabilities") ?: JSONArray()
                val all = LinkedHashSet<Any>()
                listOf(requested, more).forEach { list -> (0 until list.length()).forEach { i -> list.opt(i)?.let(all::add) } }
                requested = JSONArray(all)
                reply(request, JSONObject())
                launch { notifyCapabilities() }
            }
            "get_openid" -> {
                reply(request, JSONObject().put("state", "request"))
                launch {
                    val token = requestOpenId()
                    val credentials = (token?.let { JSONObject(it.toString()) } ?: JSONObject())
                        .put("state", if (token != null) "allowed" else "blocked")
                        .put("original_request_id", request.optString("requestId"))
                    ask("openid_credentials", credentials)
                }
            }
            "send_event", "org.matrix.msc2876.read_events", "org.matrix.msc3869.read_relations" -> {
                if (!namesRoom(data) && askedForRoom.compareAndSet(false, true)) onRoomNeeded()
                when {
                    action == "send_event" || namesRoom(data) -> refuse(request, "This widget has no room")
                    action == "org.matrix.msc2876.read_events" -> reply(request, JSONObject().put("events", JSONArray()))
                    else -> reply(request, JSONObject().put("chunk", JSONArray()))
                }
            }
            "set_always_on_screen" -> reply(request, JSONObject().put("success", false))
            else -> refuse(request, "Unknown or unsupported from-widget action: $action")
        }
    }

    /** Whether a request says for itself which room it's about. */
    private fun namesRoom(data: JSONObject) = data.opt("room_id") is String || data.opt("room_ids") is JSONArray || data.opt("room_ids") == "*"

    private companion object {
        const val LOADED = "haven-loaded"
        val VERSIONS = listOf("0.0.1", "0.0.2", "org.matrix.msc2762", "org.matrix.msc2871", "org.matrix.msc2876", "org.matrix.msc2974", "org.matrix.msc3869")
        val OWN = setOf("io.element.requires_client", "org.matrix.msc2871.any")
        val ROOM_EVENTS = Regex("^org\\.matrix\\.msc2762\\.(send|receive|m\\.send|m\\.receive)\\.(event|state_event)")
    }
}
