/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.net.Uri
import android.util.Base64
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.joinedRoomMembers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.TimeUnit

/*
 * Haven: webxdc realtime channels (joinRealtimeChannel in the webxdc spec), like Haven Desktop's (its
 * utils/WebxdcRealtime.ts): small, unsaved packets between the players of a game who are in it at the moment, such as
 * positions in an action game.
 *
 * Packets go to the room's members as to-device messages, encrypted in an encrypted room. Matrix has no way to address
 * only the players, so everyone joined gets them and the clients of those not playing drop them. That's why realtime is
 * offered only in rooms of modest size. The packets, type and limits are Desktop's, so players on either play together.
 */

/** To-device messages of this type carry the packets. */
const val WEBXDC_REALTIME_TYPE = "software.haven.webxdc.realtime"

/** Largest packet: to-device messages have to stay well inside Matrix's 64 KiB limit. */
const val WEBXDC_REALTIME_MAX_SIZE = 32_000

/** Rooms with more members than this don't get realtime, plain or encrypted. */
private const val MAX_MEMBERS = 50
private const val MAX_MEMBERS_ENCRYPTED = 20

/** How long the room's members and their devices are taken as they were last read. */
private const val MEMBERS_FRESH_MS = 60_000L

/** A packet from someone not among the members last read has them read again, at most this often. */
private const val MEMBERS_RECHECK_MS = 5_000L

/** Packets waiting to go out; past this, the oldest are dropped (they're stale by then anyway). */
private const val MAX_WAITING = 64

/**
 * A game's realtime channel in [room], for the game posted as [gameEventId]: [join] it to get the other players'
 * packets, [send] them packets, [leave] it.
 */
class WebxdcRealtime(
    private val scope: CoroutineScope,
    private val matrixClient: MatrixClient,
    private val room: JoinedRoom,
    private val gameEventId: EventId,
    okHttpClient: OkHttpClient,
) {
    // Its own client without the app's logging interceptor, so the access token can't end up in logs
    private val http = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val outgoing = Channel<ByteArray>(MAX_WAITING, BufferOverflow.DROP_OLDEST)
    private var sender: Job? = null
    private var receiver: Job? = null

    @Volatile
    private var joined = false

    private val mutex = Mutex()
    /** The room's joined members, as last read: null in a room too big for realtime. */
    private var members: Set<String>? = emptySet()
    private var membersRead = 0L

    /** The members' devices (user id to device ids), for encrypted packets. */
    private var devices: Map<String, List<String>>? = null
    private var devicesRead = 0L

    private val roomId get() = room.roomId.value
    private val ownDevice get() = matrixClient.deviceId.value

    /** Joins the channel: [onPacket] gets the other players' packets until [leave]. False in a room too big for realtime. */
    suspend fun join(onPacket: (ByteArray) -> Unit): Boolean {
        if (joined) return true
        joined = true
        if (mutex.withLock { joinedMembers(fresh = true) } == null) {
            joined = false
            return false
        }
        sender = sender ?: scope.launch { sendWaiting() }
        receiver = scope.launch { receive(onPacket) }
        return true
    }

    /** Sends a packet to the game's other players. */
    fun send(data: ByteArray) {
        if (!joined || data.size > WEBXDC_REALTIME_MAX_SIZE) return
        outgoing.trySend(data)
    }

    fun leave() {
        joined = false
        receiver?.cancel()
        receiver = null
        while (outgoing.tryReceive().isSuccess) Unit
    }

    private suspend fun sendWaiting() {
        for (data in outgoing) {
            if (!joined) continue
            try {
                sendPacket(data)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.i(e, "webxdc: a realtime packet didn't go out")
            }
        }
    }

    private suspend fun sendPacket(data: ByteArray) {
        val encrypted = room.info().isEncrypted == true
        val payload = JSONObject()
            .put("room_id", roomId)
            .put("event_id", gameEventId.value)
            .put("from_device", ownDevice)
            .put("data", Base64.encodeToString(data, Base64.NO_WRAP))
        val members = mutex.withLock { joinedMembers(fresh = false) }
        if (members == null || members.size > (if (encrypted) MAX_MEMBERS_ENCRYPTED else MAX_MEMBERS)) {
            Timber.i("webxdc: room too big for realtime")
            return
        }
        if (encrypted) {
            val ownUser = matrixClient.sessionId.value
            val targets = mutex.withLock { membersDevices(members) }
                .mapValues { (userId, ids) -> if (userId == ownUser) ids - ownDevice else ids }
                .filterValues { it.isNotEmpty() }
            if (targets.isEmpty()) return
            val failures = matrixClient.havenSendEncryptedToDevice(WEBXDC_REALTIME_TYPE, targets, payload.toString()).getOrThrow()
            if (failures.isNotEmpty()) Timber.i("webxdc: a realtime packet didn't reach %s", failures)
        } else {
            // Like Desktop: a plain message to every device of every member.
            val messages = JSONObject()
            for (userId in members) messages.put(userId, JSONObject().put("*", payload))
            val txnId = UUID.randomUUID().toString()
            raw("PUT", "/_matrix/client/v3/sendToDevice/${Uri.encode(WEBXDC_REALTIME_TYPE)}/$txnId", JSONObject().put("messages", messages))
        }
    }

    private suspend fun receive(onPacket: (ByteArray) -> Unit) {
        matrixClient.havenToDeviceMessages(listOf(WEBXDC_REALTIME_TYPE)).collect { message ->
            val packet = runCatching { JSONObject(message.contentJson) }.getOrNull() ?: return@collect
            if (packet.optString("room_id") != roomId || packet.optString("event_id") != gameEventId.value) return@collect
            val data = packet.opt("data") as? String ?: return@collect
            val fromDevice = packet.opt("from_device") as? String
            if (message.sender == matrixClient.sessionId.value && fromDevice == ownDevice) return@collect
            // Only from someone in the room the game's in, and encrypted when the room is.
            if (room.info().isEncrypted == true && !message.encrypted) return@collect
            val isMember = mutex.withLock {
                if (members?.contains(message.sender) != true && System.currentTimeMillis() - membersRead > MEMBERS_RECHECK_MS) {
                    joinedMembers(fresh = true)
                }
                // A player on a device not seen yet: it gets the next packets too.
                if (fromDevice != null && devices?.get(message.sender)?.contains(fromDevice) == false) devicesRead = 0
                members?.contains(message.sender) == true
            }
            if (!isMember) return@collect
            val bytes = runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull() ?: return@collect
            onPacket(bytes)
        }
    }

    /**
     * The room's joined members, read again when [fresh] or a while since; null in a room too big for realtime (which
     * isn't read whole for it). Call with [mutex] held.
     */
    private suspend fun joinedMembers(fresh: Boolean): Set<String>? {
        val now = System.currentTimeMillis()
        if (!fresh && now - membersRead < MEMBERS_FRESH_MS) return members
        membersRead = now
        members = if (room.info().joinedMembersCount > MAX_MEMBERS) {
            null
        } else {
            room.updateMembers()
            room.membersStateFlow.value.joinedRoomMembers().map { it.userId.value }.toSet().takeIf { it.size <= MAX_MEMBERS }
        }
        return members
    }

    /** The devices of [members], from the homeserver's key query, kept a while. Call with [mutex] held. */
    private suspend fun membersDevices(members: Set<String>): Map<String, List<String>> {
        val now = System.currentTimeMillis()
        val known = devices
        if (known != null && now - devicesRead < MEMBERS_FRESH_MS && known.keys.containsAll(members)) return known.filterKeys { it in members }
        val query = JSONObject()
        for (userId in members) query.put(userId, org.json.JSONArray())
        val response = raw("POST", "/_matrix/client/v3/keys/query", JSONObject().put("device_keys", query))
        val deviceKeys = response.optJSONObject("device_keys") ?: JSONObject()
        val read = members.associateWith { userId -> deviceKeys.optJSONObject(userId)?.keys()?.asSequence()?.toList().orEmpty() }
        devices = read
        devicesRead = now
        return read
    }

    /** A Client-Server API call the SDK doesn't wrap. */
    private suspend fun raw(method: String, path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val credentials = matrixClient.havenRawCredentials().getOrThrow()
        val request = Request.Builder()
            .url(credentials.homeserverUrl.trimEnd('/') + path)
            .header("Authorization", "Bearer ${credentials.accessToken}")
            .method(method, body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code} from $path")
            runCatching { JSONObject(response.body.string()) }.getOrDefault(JSONObject())
        }
    }
}
