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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 *
 * The exception is a bundled bridge widget's Create Profile window ([profileRooms]), which, as on Haven Desktop, may read
 * a few kinds of state of all the user's rooms (to list those that can be a profile room), invite its own bridge's bot
 * to one, download room avatars and banners, and, only if the user agrees when it asks, change a room's power levels.
 * Its post buttons may, also only if the user agrees, send messages and reactions as them to a room it names, delete
 * their own, and upload files.
 */
class RoomlessWidgetDriver(
    override val id: String,
    /** Whether to start once the widget's page has loaded, rather than when it says it's ready. */
    private val startOnLoad: Boolean,
    /** The user's OpenID token for the widget, or null when they said no. */
    private val requestOpenId: suspend () -> JSONObject?,
    /** The widget asked to read or send a room's events: the first time of this run. */
    private val onRoomNeeded: () -> Unit,
    /** For a bundled bridge widget: what its Create Profile window may do. */
    private val profileRooms: ProfileRooms? = null,
) : MatrixWidgetDriver {
    /** What a bundled bridge widget may do in the user's rooms, for its Create Profile window. */
    interface ProfileRooms {
        /** The localpart of the bridge's bot, such as "fediverse": the only user it may invite. */
        val botLocalpart: String

        /** Asks the user to let the widget do what [descriptions] say. */
        suspend fun approve(descriptions: List<String>): Boolean

        /** The state events of [type] (and [stateKey], when given) in each room the user is in, with their room_id. */
        suspend fun readState(type: String, stateKey: String?): List<JSONObject>

        /** Sends a state event as the user. Its event ID. */
        suspend fun sendState(roomId: String, type: String, stateKey: String, content: JSONObject): String

        /** The user, whose own membership it may read. */
        val userId: String

        /** Sends a message-like event as the user, encrypted in an encrypted room. Its event ID. */
        suspend fun sendEvent(roomId: String, type: String, content: JSONObject): String

        /** Deletes one of the user's own events. The redaction's event ID. */
        suspend fun redactOwn(roomId: String, eventId: String): String

        /** Uploads the file a request's [data] is about (see WidgetUploads). Its mxc:// URI. */
        suspend fun upload(data: JSONObject): String

        /** An mxc:// file's bytes, or null when it can't be had. */
        suspend fun download(contentUri: String): ByteArray?
    }

    private val outgoing = Channel<String>(Channel.UNLIMITED)
    override val incomingMessages: Flow<String> = outgoing.receiveAsFlow()

    private val incoming = Channel<JSONObject>(Channel.UNLIMITED)
    private val nextId = AtomicInteger(1)
    private val waiting = HashMap<String, CompletableDeferred<JSONObject>>()
    private val started = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val askedForRoom = AtomicBoolean(false)
    private var requested = JSONArray()
    private var approved: Set<String> = emptySet()
    private val askedPowerLevels = AtomicBoolean(false)
    private var powerLevelsAllowed = false
    private var askedPosting = false
    private var postingAllowed = false

    /** The user is asked one thing at a time, and the widget told once they've answered. */
    private val notifying = Mutex()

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

    private suspend fun notifyCapabilities() = notifying.withLock {
        val all = (0 until requested.length()).mapNotNull { requested.opt(it) as? String }
        val profile = profileRooms
        val list = if (profile == null) {
            // Letting it try with a room's events lets it ask for a room; there's nothing it could reach without one
            all.filter { it in OWN || ROOM_EVENTS.containsMatchIn(it) }
        } else {
            if (SEND_POWER_LEVELS in all && askedPowerLevels.compareAndSet(false, true)) {
                // Not given without asking: the user is asked when the widget asks for it
                powerLevelsAllowed = profile.approve(listOf("Change the power levels of a room you choose"))
            }
            if (!askedPosting && all.any(::isPosting)) {
                askedPosting = true
                postingAllowed = profile.approve(
                    listOf(
                        "Send messages and reactions as you, in any of your rooms",
                        "Delete messages and reactions you sent",
                        "Upload files as you",
                        "See your rooms' addresses, spaces and custom emoji",
                    )
                )
            }
            all.filter {
                if (isPosting(it)) return@filter postingAllowed
                if (it.startsWith(SEND_EVENT)) return@filter false
                it in OWN || it == TIMELINE_ALL || it == DOWNLOAD_FILE ||
                    it.removePrefix(RECEIVE_STATE) in PROFILE_STATE_TYPES ||
                    it == "$RECEIVE_MEMBER#${profile.userId}" ||
                    it.startsWith("$SEND_MEMBER#") && isBot(it.substringAfter('#')) ||
                    it == SEND_POWER_LEVELS && powerLevelsAllowed ||
                    // As for any widget without a room: to be able to ask for one
                    ROOM_EVENTS.containsMatchIn(it) && !it.startsWith(SEND_STATE)
            }
        }
        approved = list.toSet()
        ask("notify_capabilities", JSONObject().put("requested", requested).put("approved", JSONArray(list)))
    }

    /** Whether it's for the widget's post buttons, which act as the user: as on Haven Desktop, they're asked first. */
    private fun isPosting(capability: String) = capability == UPLOAD_FILE ||
        capability.startsWith(SEND_EVENT) && capability.removePrefix(SEND_EVENT) in POST_TYPES ||
        capability.startsWith(RECEIVE_STATE) && capability.removePrefix(RECEIVE_STATE) in POSTING_STATE_TYPES

    /** Whether [userId] is the bridge's bot, on any server. */
    private fun isBot(userId: String): Boolean {
        val bot = profileRooms?.botLocalpart ?: return false
        return userId.startsWith("@$bot:") && userId.length > bot.length + 2
    }

    /** All the user's rooms: "*", or ["*"] as older bridge widgets ask. */
    private fun asksAllRooms(data: JSONObject): Boolean = when (val ids = data.opt("room_ids")) {
        "*" -> true
        is JSONArray -> ids.length() == 1 && ids.opt(0) == "*"
        else -> false
    }

    /** The room IDs [data] names, or null for all. */
    private fun roomIdsOf(data: JSONObject): Set<String>? = when (val ids = data.opt("room_ids")) {
        is JSONArray -> (0 until ids.length()).mapNotNull { ids.opt(it) as? String }.toSet().takeUnless { "*" in it }
        "*" -> null
        else -> (data.opt("room_id") as? String)?.let { setOf(it) } ?: emptySet()
    }

    /** A bridge widget's Create Profile window: true when this is one of its requests, and it was answered. */
    private fun CoroutineScope.answerProfileRequest(action: String, request: JSONObject, data: JSONObject): Boolean {
        val profile = profileRooms ?: return false
        when (action) {
            "org.matrix.msc2876.read_events" -> {
                val type = data.opt("type") as? String ?: return false
                // A string, or true for every state key of the type
                val stateKey = data.opt("state_key")
                if (stateKey == null || !namesRoom(data) && !asksAllRooms(data)) return false
                val isOwnMembership = type == "m.room.member" && stateKey == profile.userId && "$RECEIVE_MEMBER#$stateKey" in approved
                if (TIMELINE_ALL !in approved || !isOwnMembership && (RECEIVE_STATE + type !in approved || type !in PROFILE_STATE_TYPES + POSTING_STATE_TYPES)) {
                    refuse(request, "Not allowed to read $type")
                    return true
                }
                val rooms = roomIdsOf(data)
                launch {
                    runCatching { profile.readState(type, stateKey as? String) }
                        .onSuccess { events ->
                            val found = events.filter { rooms == null || it.optString("room_id") in rooms }
                            reply(request, JSONObject().put("events", JSONArray(found)))
                        }
                        .onFailure {
                            Timber.w(it, "Couldn't read rooms' state for a widget")
                            refuse(request, "Couldn't read the rooms")
                        }
                }
                return true
            }
            "send_event" -> {
                val roomId = data.opt("room_id") as? String ?: return false
                val type = data.optString("type")
                val content = data.optJSONObject("content") ?: JSONObject()
                if (!data.has("state_key")) {
                    post(profile, request, roomId, type, content)
                    return true
                }
                val stateKey = data.opt("state_key") as? String ?: return false
                val allowed = when (type) {
                    // Only inviting its bridge's bot
                    "m.room.member" -> isBot(stateKey) && SEND_MEMBER + "#" + stateKey in approved && content.optString("membership") == "invite"
                    "m.room.power_levels" -> stateKey.isEmpty() && SEND_POWER_LEVELS in approved
                    else -> false
                }
                if (!allowed) {
                    refuse(request, "Not allowed to send $type")
                    return true
                }
                launch {
                    runCatching { profile.sendState(roomId, type, stateKey, content) }
                        .onSuccess { reply(request, JSONObject().put("room_id", roomId).put("event_id", it)) }
                        .onFailure {
                            Timber.w(it, "Couldn't send a widget's state event")
                            refuse(request, it.message ?: "Couldn't send it")
                        }
                }
                return true
            }
            UPLOAD_FILE -> {
                if (UPLOAD_FILE !in approved) {
                    refuse(request, "Not allowed to upload files")
                    return true
                }
                launch {
                    runCatching { profile.upload(data) }
                        .onSuccess { reply(request, JSONObject().put("content_uri", it)) }
                        .onFailure {
                            Timber.w(it, "Couldn't upload a widget's file")
                            val isTooLarge = (it as? HavenHttpException)?.isTooLarge == true
                            refuse(request, if (isTooLarge) "The file is too big for your server" else "Couldn't upload the file")
                        }
                }
                return true
            }
            DOWNLOAD_FILE -> {
                val uri = data.opt("content_uri") as? String
                if (DOWNLOAD_FILE !in approved || uri == null || !uri.startsWith("mxc://")) {
                    refuse(request, "Not allowed to download it")
                    return true
                }
                launch {
                    val bytes = runCatching { profile.download(uri) }.getOrNull()
                    if (bytes == null || bytes.size > MAX_DOWNLOAD) {
                        refuse(request, "Couldn't download it")
                    } else {
                        // The page Haven puts widgets in makes it a Blob, as the widget API's file is
                        reply(request, JSONObject().put(FILE_BASE64, android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
                    }
                }
                return true
            }
        }
        return false
    }

    /** For the widget's post buttons: sends a message or reaction as the user, or deletes one of theirs. */
    private fun CoroutineScope.post(profile: ProfileRooms, request: JSONObject, roomId: String, type: String, content: JSONObject) {
        if (TIMELINE_ALL !in approved || type !in POST_TYPES || SEND_EVENT + type !in approved) {
            refuse(request, "Not allowed to send $type")
            return
        }
        launch {
            runCatching {
                if (type == REDACTION) {
                    val eventId = content.opt("redacts") as? String ?: request.optJSONObject("data")?.opt("redacts") as? String
                    profile.redactOwn(roomId, requireNotNull(eventId) { "No event to delete" })
                } else {
                    profile.sendEvent(roomId, type, content)
                }
            }
                .onSuccess { reply(request, JSONObject().put("room_id", roomId).put("event_id", it)) }
                .onFailure {
                    Timber.w(it, "Couldn't send a widget's event")
                    refuse(request, it.message ?: "Couldn't send it")
                }
        }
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
        val action = request.optString("action")
        if (action in PROFILE_ACTIONS && answerProfileRequest(action, request, data)) return
        when (action) {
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
        val VERSIONS = listOf(
            "0.0.1", "0.0.2", "org.matrix.msc2762", "org.matrix.msc2871", "org.matrix.msc2876", "org.matrix.msc2974", "org.matrix.msc3869",
            "org.matrix.msc4039",
        )
        const val TIMELINE_ALL = "org.matrix.msc2762.timeline:*"
        const val DOWNLOAD_FILE = "org.matrix.msc4039.download_file"
        const val UPLOAD_FILE = "org.matrix.msc4039.upload_file"
        const val SEND_EVENT = "org.matrix.msc2762.send.event:"
        const val REDACTION = "m.room.redaction"
        val POST_TYPES = setOf("m.room.message", "m.reaction", REDACTION)
        const val RECEIVE_MEMBER = "org.matrix.msc2762.receive.state_event:m.room.member"
        const val RECEIVE_STATE = "org.matrix.msc2762.receive.state_event:"
        const val SEND_STATE = "org.matrix.msc2762.send.state_event"
        const val SEND_MEMBER = "org.matrix.msc2762.send.state_event:m.room.member"
        const val SEND_POWER_LEVELS = "org.matrix.msc2762.send.state_event:m.room.power_levels"
        val PROFILE_ACTIONS = setOf("send_event", "org.matrix.msc2876.read_events", DOWNLOAD_FILE, UPLOAD_FILE)
        const val FILE_BASE64 = "haven_file_base64"
        const val MAX_DOWNLOAD = 20L * 1024 * 1024

        /** The state a bridge widget's Create Profile window reads of the user's rooms. */
        val PROFILE_STATE_TYPES = setOf(
            "org.matrix.msc4501.social.profile_user_id",
            "m.room.create",
            "m.room.name",
            "m.room.avatar",
            "m.room.topic",
            "page.codeberg.everypizza.room.banner",
            "m.room.power_levels",
            // The bridges in each room (MSC2346, and its unstable type), for their icons
            "m.bridge",
            "uk.half-shot.bridge",
        )

        /** What its post buttons read besides, to list rooms to post in, and for custom emoji. */
        val POSTING_STATE_TYPES = setOf("m.room.canonical_alias", "m.space.parent", "m.room.image_pack", "im.ponies.room_emotes")
        val OWN = setOf("io.element.requires_client", "org.matrix.msc2871.any")
        val ROOM_EVENTS = Regex("^org\\.matrix\\.msc2762\\.(send|receive|m\\.send|m\\.receive)\\.(event|state_event)")
    }
}
