/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.AppRoom
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** A room the user is in, as apps need to know it. */
class HavenRoom(
    val room: AppRoom,
    val isSpace: Boolean,
    val isEncrypted: Boolean,
    /** The room's widgets: its `im.vector.modular.widgets` events, removed ones too. */
    val widgets: List<JSONObject>,
    private val powerLevels: JSONObject?,
    private val create: JSONObject?,
    val lastActive: Long,
) {
    val roomId get() = room.roomId

    fun maySendMessage(userId: String) = powerOf(userId) >= required("m.room.message", isState = false)

    fun maySendState(userId: String, type: String) = powerOf(userId) >= required(type, isState = true)

    private fun required(type: String, isState: Boolean): Long {
        val content = powerLevels?.optJSONObject("content") ?: return 0
        return content.optJSONObject("events")?.level(type)
            ?: content.level(if (isState) "state_default" else "events_default")
            ?: if (isState) 50 else 0
    }

    private fun powerOf(userId: String): Long {
        val createContent = create?.optJSONObject("content")
        val creator = create?.optString("sender")
        // From room version 12 on, a room's creators aren't in its power levels: they're above them all
        val version = createContent?.optString("room_version").orEmpty()
        if ((version.toIntOrNull() ?: 0) >= 12 || version.startsWith("org.matrix.hydra")) {
            val more = createContent?.optJSONArray("additional_creators")
            if (userId == creator || more != null && (0 until more.length()).any { more.opt(it) == userId }) return Long.MAX_VALUE
        }
        val content = powerLevels?.optJSONObject("content") ?: return if (userId == creator) 100 else 0
        return content.optJSONObject("users")?.level(userId) ?: content.level("users_default") ?: 0
    }

    private fun JSONObject.level(key: String): Long? = when (val value = opt(key)) {
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }
}

/**
 * Haven: the rooms the user is in, with their widgets and who may do what there. SchildiChat's room list only loads rooms
 * as it scrolls, and the SDK's sync doesn't bring widgets: one sliding sync request of Haven's own brings it all.
 */
@SingleIn(SessionScope::class)
@Inject
class HavenRooms(
    private val matrixClient: MatrixClient,
    private val http: HavenHttp,
) {
    private val mutex = Mutex()
    private var rooms: List<HavenRoom> = emptyList()
    private var read = 0L

    val me get() = matrixClient.sessionId.value

    /** The rooms, the latest active first. Throws when they can't be read. [fresh]: not those read a moment ago. */
    suspend fun list(fresh: Boolean = false): List<HavenRoom> = mutex.withLock {
        val now = System.currentTimeMillis()
        if (fresh || now - read > FRESH_MS) {
            rooms = fetch()
            read = now
        }
        rooms
    }

    suspend fun get(roomId: String): HavenRoom? = list().firstOrNull { it.roomId == roomId }

    /** Whether the user is in the room. Null when that isn't known. */
    suspend fun isIn(roomId: String): Boolean? = runCatching { get(roomId) != null }.getOrNull()

    private suspend fun fetch(): List<HavenRoom> {
        fun state(type: String, key: String) = JSONArray().put(type).put(key)
        val list = JSONObject()
            .put("ranges", JSONArray().put(JSONArray().put(0).put(MAX_ROOMS)))
            .put("timeline_limit", 0)
            .put(
                "required_state",
                JSONArray()
                    .put(state(WIDGET_EVENT_TYPE, "*"))
                    .put(state("m.room.power_levels", ""))
                    .put(state("m.room.create", ""))
                    .put(state("m.room.encryption", "")),
            )
            .put("filters", JSONObject().put("is_invite", false))
        val body = JSONObject().put("conn_id", "haven-app-rooms").put("lists", JSONObject().put("rooms", list))
        val response = http.call("POST", "/_matrix/client/unstable/org.matrix.simplified_msc3575/sync?timeout=0", body)
        val found = response.optJSONObject("rooms") ?: return emptyList()
        return found.keys().asSequence().mapNotNull { id -> found.optJSONObject(id)?.let { parse(id, it) } }
            .sortedByDescending { it.lastActive }
            .toList()
    }

    private fun parse(roomId: String, json: JSONObject): HavenRoom {
        val state = json.optJSONArray("required_state").objects()
        val heroes = json.optJSONArray("heroes").objects()
        fun event(type: String) = state.firstOrNull { it.optString("type") == type }
        val create = event("m.room.create")
        val name = json.text("name")
            ?: heroes.mapNotNull { it.text("displayname") ?: it.text("user_id") }.joinToString(", ").ifEmpty { roomId }
        return HavenRoom(
            room = AppRoom(roomId, name, json.text("avatar") ?: heroes.singleOrNull()?.text("avatar_url")),
            isSpace = create?.optJSONObject("content")?.optString("type") == "m.space",
            isEncrypted = event("m.room.encryption") != null,
            widgets = state.filter { it.optString("type") == WIDGET_EVENT_TYPE },
            powerLevels = event("m.room.power_levels"),
            create = create,
            lastActive = json.optLong("bump_stamp"),
        )
    }

    private fun JSONArray?.objects(): List<JSONObject> = this?.let { (0 until length()).mapNotNull(::optJSONObject) }.orEmpty()

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }

    companion object {
        const val WIDGET_EVENT_TYPE = "im.vector.modular.widgets"
        private const val MAX_ROOMS = 4999
        private const val FRESH_MS = 60_000L
    }
}
