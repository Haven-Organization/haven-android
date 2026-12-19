/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.haven

import android.net.Uri
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.BaseRoom
import io.element.android.libraries.matrix.api.room.havenStateEventsRaw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Haven: replies a bridge sent for the user. Replying from a bridge widget to a post in a room the user isn't in, the
 * room's bridge bot sends the reply for them, with an MSC4144 per-message profile naming them. Such a reply counts as the
 * user's own when it's from the room's own bridge bot (the `bridgebot` of its `m.bridge` / `uk.half-shot.bridge` state)
 * and its per-message profile's `id` is the user.
 *
 * The user can't edit or redact the bot's event, so its Edit and Delete go through the bridge's widget API
 * (`/widget/api/post/own`, `post/edit`, `post/delete`), signed in the way its widget is: an OpenID token from the
 * homeserver, exchanged at `/widget/api/session`. The bridge is found from its widget in the room (one its bot added),
 * else the `software.haven.bridges` entry of its bot's homeserver's well-known (then the user's own).
 */
@SingleIn(SessionScope::class)
@Inject
class HavenBridgePosts(
    private val matrixClient: MatrixClient,
    okHttpClient: OkHttpClient,
) {
    /** One of the user's own posts as the bridge has it, to edit. */
    data class OwnPost(val editable: Boolean, val body: String, val formattedBody: String?, val hasMedia: Boolean)

    class BridgeException(val statusCode: Int, message: String) : IOException(message)

    /** A room's bridge: its bot, and the `protocol.id` of its bridge state (the key in `software.haven.bridges`). */
    private data class RoomBridge(val bot: String, val protocol: String?)

    private val httpClient = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val roomBridges = ConcurrentHashMap<RoomId, List<RoomBridge>>()
    private val roomBridgesLock = Mutex()

    // The bridge's address, by room and bot
    private val baseUrls = ConcurrentHashMap<Pair<RoomId, String>, String>()

    // Sessions with the bridges, by address
    private val sessions = ConcurrentHashMap<String, String>()
    private val sessionLock = Mutex()

    // The bridge-sent replies seen to be the user's: event -> (room, bot), for Edit and Delete
    private val bridgedOwn = ConcurrentHashMap<EventId, Pair<RoomId, String>>()

    // Whether the bridge says each can be edited, once it has answered
    private val editable = ConcurrentHashMap<EventId, Boolean>()

    /**
     * Whether [sender]'s event in [room], sent with a per-message profile of [perMessageProfileId], is a reply the room's
     * bridge bot sent for the user. Remembers it, for [isKnownBridgedOwn].
     */
    suspend fun isBridgedOwn(room: BaseRoom, eventId: EventId?, sender: UserId, perMessageProfileId: String?): Boolean =
        isBridgedOwn(room.roomId, eventId, sender, perMessageProfileId, room)

    /** As [isBridgedOwn], in a room by its ID: one the user hasn't joined (a peeked post) too. */
    suspend fun isBridgedOwn(
        roomId: RoomId,
        eventId: EventId?,
        sender: UserId,
        perMessageProfileId: String?,
        room: BaseRoom? = null,
    ): Boolean {
        val me = matrixClient.sessionId
        // Cheap for any other event: only one naming the user is looked into
        if (perMessageProfileId != me.value || sender == me) return false
        val isOwn = bridgesOf(roomId, room).any { it.bot == sender.value }
        if (isOwn && eventId != null) bridgedOwn[eventId] = roomId to sender.value
        return isOwn
    }

    /** Whether [eventId] has been seen to be a reply a bridge sent for the user (see [isBridgedOwn]). */
    fun isKnownBridgedOwn(eventId: EventId): Boolean = bridgedOwn.containsKey(eventId)

    /** The post as the bridge has it, and whether it can be edited. A failure (404) when it isn't the user's. */
    suspend fun own(room: BaseRoom, eventId: EventId): Result<OwnPost> = own(room.roomId, eventId)

    /** As [own], in a room by its ID. */
    suspend fun own(roomId: RoomId, eventId: EventId): Result<OwnPost> =
        bridgeCall(roomId, eventId, "post/own", postRef(roomId, eventId)).map { json ->
            OwnPost(
                editable = json.optBoolean("editable"),
                body = json.optString("body"),
                formattedBody = json.optString("formatted_body").takeIf { it.isNotEmpty() },
                hasMedia = json.optJSONObject("media") != null,
            )
        }

    /** Whether the bridge says [eventId] can be edited: asked once, false while it can't be asked. */
    suspend fun isEditable(roomId: RoomId, eventId: EventId): Boolean {
        editable[eventId]?.let { return it }
        return own(roomId, eventId)
            .onFailure { Timber.w(it, "Couldn't ask the bridge about $eventId") }
            .getOrNull()?.editable
            ?.also { editable[eventId] = it } == true
    }

    /** Edits the reply's words (a media post's caption: the attachment stays), through its bridge. */
    suspend fun edit(room: BaseRoom, eventId: EventId, body: String, formattedBody: String?): Result<Unit> =
        edit(room.roomId, eventId, body, formattedBody)

    /** As [edit], in a room by its ID. */
    suspend fun edit(roomId: RoomId, eventId: EventId, body: String, formattedBody: String?): Result<Unit> {
        val content = JSONObject().put("body", body)
        if (formattedBody != null) {
            content.put("format", "org.matrix.custom.html").put("formatted_body", formattedBody)
        }
        return bridgeCall(roomId, eventId, "post/edit", postRef(roomId, eventId).put("content", content)).map { }
    }

    /** Deletes the reply, on its network and in Matrix, through its bridge. */
    suspend fun delete(room: BaseRoom, eventId: EventId): Result<Unit> = delete(room.roomId, eventId)

    /** As [delete], in a room by its ID. */
    suspend fun delete(roomId: RoomId, eventId: EventId): Result<Unit> =
        bridgeCall(roomId, eventId, "post/delete", postRef(roomId, eventId)).map { }

    private fun postRef(roomId: RoomId, eventId: EventId) = JSONObject().put("room_id", roomId.value).put("event_id", eventId.value)

    private suspend fun bridgesOf(roomId: RoomId, room: BaseRoom?): List<RoomBridge> {
        roomBridges[roomId]?.let { return it }
        return roomBridgesLock.withLock {
            roomBridges[roomId]?.let { return@withLock it }
            val bridges = runCatching { readBridges(roomId, room) }
                .onFailure { Timber.w(it, "Couldn't read the bridges of $roomId") }
                .getOrNull()
            // Only remembered once read: a room that couldn't be read is tried again next time
            bridges?.also { roomBridges[roomId] = it }
        }.orEmpty()
    }

    private suspend fun readBridges(roomId: RoomId, room: BaseRoom?): List<RoomBridge> =
        stateEvents(roomId, room, BRIDGE_STATE_TYPES)
            .mapNotNull { json ->
                val content = runCatching { JSONObject(json).optJSONObject("content") }.getOrNull() ?: return@mapNotNull null
                val bot = content.optString("bridgebot").takeIf { it.startsWith("@") } ?: return@mapNotNull null
                RoomBridge(bot, content.optJSONObject("protocol")?.optString("id")?.takeIf { it.isNotEmpty() })
            }
            .distinct()

    /**
     * The room's state events of [types] (raw JSON of whole events): from the SDK for a room it has, else from the server
     * (a room the user hasn't joined, readable by anyone).
     */
    private suspend fun stateEvents(roomId: RoomId, room: BaseRoom?, types: List<String>): List<String> {
        if (room != null) return types.flatMap { room.havenStateEventsRaw(it) }
        // Only rooms the SDK has (getRoom can wait indefinitely for any other)
        if (matrixClient.getRoomInfo(roomId).getOrNull() != null) {
            matrixClient.getRoom(roomId)?.use { known -> return types.flatMap { known.havenStateEventsRaw(it) } }
        }
        val state = JSONArray(homeserverCall("GET", "/_matrix/client/v3/rooms/${Uri.encode(roomId.value)}/state", null))
        return (0 until state.length()).mapNotNull { state.optJSONObject(it) }
            .filter { it.optString("type") in types }
            .map { it.toString() }
    }

    /** Calls the API of the bridge whose bot sent [eventId], signing in (again, when its session has expired) as needed. */
    private suspend fun bridgeCall(roomId: RoomId, eventId: EventId, route: String, body: JSONObject): Result<JSONObject> = runCatching {
        val bridges = bridgesOf(roomId, null)
        val bot = bridgedOwn[eventId]?.second ?: bridges.firstOrNull()?.bot ?: throw IOException("This room has no bridge")
        val bridge = bridges.firstOrNull { it.bot == bot } ?: RoomBridge(bot, null)
        val base = baseUrlOf(roomId, bridge) ?: throw IOException("Couldn't find the bridge")
        val first = runCatching { post(base, route, body, sessionOf(base, renew = false)) }
        val unauthorized = (first.exceptionOrNull() as? BridgeException)?.statusCode == 401
        if (unauthorized) post(base, route, body, sessionOf(base, renew = true)) else first.getOrThrow()
    }

    private suspend fun sessionOf(base: String, renew: Boolean): String = sessionLock.withLock {
        if (!renew) sessions[base]?.let { return@withLock it }
        val openId = JSONObject(
            homeserverCall("POST", "/_matrix/client/v3/user/${Uri.encode(matrixClient.sessionId.value)}/openid/request_token", JSONObject())
        )
        val session = post(
            base,
            "session",
            JSONObject()
                .put("access_token", openId.getString("access_token"))
                .put("matrix_server_name", openId.getString("matrix_server_name")),
            session = null,
        ).getString("session_id")
        sessions[base] = session
        session
    }

    private suspend fun baseUrlOf(roomId: RoomId, bridge: RoomBridge): String? {
        val key = roomId to bridge.bot
        baseUrls[key]?.let { return it }
        val base = runCatching { widgetBaseUrl(roomId, bridge.bot) }.getOrNull()
            ?: bridge.protocol?.let { protocol ->
                listOf(bridge.bot.substringAfter(':'), matrixClient.sessionId.value.substringAfter(':'))
                    .distinct()
                    .firstNotNullOfOrNull { server -> wellKnownBridge(server, protocol) }
            }
        return base?.also { baseUrls[key] = it }
    }

    /** Where the bridge's widget in the room (one its bot added) is served: the bridge's address. */
    private suspend fun widgetBaseUrl(roomId: RoomId, bot: String): String? =
        stateEvents(roomId, null, WIDGET_STATE_TYPES)
            .firstNotNullOfOrNull { json ->
                val event = runCatching { JSONObject(json) }.getOrNull() ?: return@firstNotNullOfOrNull null
                if (event.optString("sender") != bot) return@firstNotNullOfOrNull null
                event.optJSONObject("content")?.optString("url")?.takeIf { it.startsWith("https://") }?.let(::bridgeAddressOf)
            }

    private suspend fun wellKnownBridge(server: String, protocol: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url("https://$server/.well-known/matrix/client").get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                JSONObject(response.body.string()).optJSONObject("software.haven.bridges")?.optString(protocol)
                    ?.takeIf { it.startsWith("https://") }
                    ?.trimEnd('/')
            }
        }.onFailure { Timber.w(it, "Couldn't read the well-known of $server") }.getOrNull()
    }

    private suspend fun post(base: String, route: String, body: JSONObject, session: String?): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$base/widget/api/$route")
            .apply { session?.let { header("Authorization", "Bearer $it") } }
            .post(body.toString().toRequestBody(JSON))
            .build()
        httpClient.newCall(request).execute().use { response ->
            val json = response.body.string().takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
            if (!response.isSuccessful) {
                throw BridgeException(response.code, json.optString("detail").ifEmpty { "HTTP ${response.code}" })
            }
            json
        }
    }

    /** A call to the user's homeserver, as them: the response's text. */
    private suspend fun homeserverCall(method: String, path: String, body: JSONObject?): String = withContext(Dispatchers.IO) {
        val credentials = matrixClient.havenRawCredentials().getOrThrow()
        val request = Request.Builder()
            .url(credentials.homeserverUrl.trimEnd('/') + path)
            .header("Authorization", "Bearer ${credentials.accessToken}")
            .method(method, body?.toString()?.toRequestBody(JSON))
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} from the homeserver")
            response.body.string()
        }
    }

    companion object {
        private val BRIDGE_STATE_TYPES = listOf("m.bridge", "uk.half-shot.bridge")
        private val WIDGET_STATE_TYPES = listOf("m.widget", "im.vector.modular.widgets")
        private val JSON = "application/json".toMediaType()

        /** The bridge's address from its widget's URL: what's before `/widget`, else the URL's origin. */
        internal fun bridgeAddressOf(widgetUrl: String): String? {
            val uri = runCatching { Uri.parse(widgetUrl) }.getOrNull() ?: return null
            val authority = uri.encodedAuthority ?: return null
            val path = uri.encodedPath.orEmpty()
            val prefix = path.indexOf("/widget").takeIf { it >= 0 }?.let { path.substring(0, it) }.orEmpty()
            return "${uri.scheme}://$authority" + prefix.trimEnd('/')
        }
    }
}
