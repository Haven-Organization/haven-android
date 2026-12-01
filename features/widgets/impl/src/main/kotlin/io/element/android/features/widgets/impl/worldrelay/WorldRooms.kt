/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val SEEN_MAX = 20_000

/** A world, the Buzzar space, or an invite to a world, as sync last had it. */
internal class WorldRoom(val roomId: String) {
    /** Whether it's "join" or "invite". Anything else is a room the app knows nothing of. */
    var membership: String = "leave"
    val state = LinkedHashMap<Pair<String, String>, JsonObject>()
    var typing: List<String> = emptyList()
    var joinedCount: Int? = null

    /** Whether all its members are in [state], rather than only some. */
    var hasMembers = false

    /** Events of it the app was given, or that came by. */
    val seen = LinkedHashSet<String>()

    fun event(type: String, key: String = ""): JsonObject? = state[type to key]

    fun content(type: String, key: String = ""): JsonObject? = event(type, key)?.get("content") as? JsonObject

    val type: String? get() = content("m.room.create")?.get("type").textOrNull()

    val isEncrypted: Boolean get() = event("m.room.encryption") != null

    val creator: String? get() = event("m.room.create")?.get("sender").textOrNull()

    val joinRule: String get() = content("m.room.join_rules")?.get("join_rule").textOrNull() ?: "invite"

    val name: String?
        get() = content("m.room.name")?.get("name").textOrNull()?.takeIf { it.isNotBlank() }
            ?: content("m.room.canonical_alias")?.get("alias").textOrNull()

    fun events(type: String): List<JsonObject> = state.filterKeys { it.first == type }.values.toList()

    fun isJoined(userId: String): Boolean = content("m.room.member", userId)?.get("membership").textOrNull() == "join"

    fun powerLevel(userId: String): Double {
        val levels = content("m.room.power_levels")
        return (levels?.get("users") as? JsonObject)?.get(userId).numberOrNull() ?: levels?.get("users_default").numberOrNull() ?: 0.0
    }

    /** Whether it's new here. */
    fun markSeen(eventId: String): Boolean {
        val added = seen.add(eventId)
        if (seen.size > SEEN_MAX) seen.remove(seen.first())
        return added
    }
}

/** What happened in a sync. */
internal sealed interface WorldChange {
    /** New to the app, or another membership: all of it. */
    data class Room(val room: WorldRoom) : WorldChange

    data class Gone(val roomId: String, val wasWorld: Boolean) : WorldChange

    data class State(val room: WorldRoom, val event: JsonObject) : WorldChange

    data class Timeline(val room: WorldRoom, val event: JsonObject) : WorldChange

    /** Some of its chat was missed. */
    data class Reset(val room: WorldRoom) : WorldChange

    data class Typing(val room: WorldRoom) : WorldChange

    data class AccountData(val type: String, val content: JsonObject) : WorldChange

    data class Ignored(val userIds: List<String>) : WorldChange
}

/**
 * The user's worlds, from the answers to a sync of nothing else (see [WorldSync]). Kept on one thread.
 */
internal class WorldRooms(private val me: String) {
    val rooms = LinkedHashMap<String, WorldRoom>()
    val accountData = LinkedHashMap<String, JsonObject>()
    var ignored: List<String> = emptyList()
        private set

    /** The room whose chat and members are followed. */
    var followed: String? = null
        set(value) {
            field = value
            followedIsNew = value != null
        }

    /** Its first answer says again what was read when it was entered. */
    private var followedIsNew = false

    /** The room the user's setting says is the Buzzar space. */
    val spaceId: String? get() = accountData[SPACE_POINTER]?.get("room_id").textOrNull()

    /** What kind of room the app may know this one as, by the room's own create event. */
    fun kindOf(room: WorldRoom): RoomKind? = when {
        room.isEncrypted -> null
        room.type == WORLD_TYPE -> RoomKind.World
        room.type == "m.space" && room.roomId == spaceId && room.creator == me -> RoomKind.Space
        else -> null
    }

    /** Takes in a sync's answer. A [fresh] one, of a new connection, says all there is. */
    fun apply(response: JsonObject, fresh: Boolean): List<WorldChange> {
        val changes = ArrayList<WorldChange>()
        val extensions = response["extensions"] as? JsonObject
        val spaceBefore = spaceId
        ((extensions?.get("account_data") as? JsonObject)?.get("global") as? JsonArray).orEmpty().forEach { applyAccountData(it, changes) }
        val answered = response["rooms"] as? JsonObject ?: JsonObject(emptyMap())
        for ((roomId, value) in answered) if (value is JsonObject) applyRoom(roomId, value, fresh, changes)
        if (fresh) {
            (rooms.keys - answered.keys).toList().forEach { remove(it, changes) }
        }
        // The Buzzar space is known by its setting
        if (spaceId != spaceBefore) rooms[spaceId]?.let { changes += WorldChange.Room(it) }
        val typing = (extensions?.get("typing") as? JsonObject)?.get("rooms") as? JsonObject
        typing?.forEach { (roomId, value) ->
            val room = rooms[roomId]?.takeIf { roomId == followed } ?: return@forEach
            val users = ((value as? JsonObject)?.get("content") as? JsonObject)?.get("user_ids") as? JsonArray
            room.typing = users.orEmpty().mapNotNull { it.textOrNull() }
            changes += WorldChange.Typing(room)
        }
        return changes
    }

    private fun applyAccountData(value: JsonElement, changes: MutableList<WorldChange>) {
        val type = (value as? JsonObject)?.get("type").textOrNull() ?: return
        val content = (value as JsonObject)["content"] as? JsonObject ?: return
        if (type == "m.ignored_user_list") {
            ignored = (content["ignored_users"] as? JsonObject)?.keys?.toList().orEmpty()
            changes += WorldChange.Ignored(ignored)
        } else if (canSeeAccountData(type)) {
            // Nothing else of the account's is kept
            accountData[type] = content
            changes += WorldChange.AccountData(type, content)
        }
    }

    private fun applyRoom(roomId: String, answer: JsonObject, fresh: Boolean, changes: MutableList<WorldChange>) {
        val invite = (answer["invite_state"] ?: answer["stripped_state"]) as? JsonArray
        val room = rooms.getOrPut(roomId) { WorldRoom(roomId) }
        val before = room.membership
        answer["joined_count"].numberOrNull()?.let { room.joinedCount = it.toInt() }
        if (invite != null) {
            room.state.clear()
            room.hasMembers = false
            invite.forEach { put(room, it) }
            // Servers send the same of rooms knocked on
            if (room.content("m.room.member", me)?.get("membership").textOrNull() != "invite") {
                remove(roomId, changes)
                return
            }
            // What an invite says of itself: nothing that says otherwise is known
            room.membership = "invite"
            changes += WorldChange.Room(room)
            return
        }
        if (fresh || before != "join") {
            room.state.clear()
            room.hasMembers = false
        }
        val changed = (answer["required_state"] as? JsonArray).orEmpty().mapNotNull { put(room, it) }
        room.content("m.room.member", me)?.get("membership").textOrNull()?.let { room.membership = it }
        if (room.membership != "join") {
            remove(roomId, changes)
            return
        }
        if (fresh || before != "join") changes += WorldChange.Room(room) else changed.forEach { changes += WorldChange.State(room, it) }
        applyTimeline(room, answer, fresh, changes)
    }

    private fun applyTimeline(room: WorldRoom, answer: JsonObject, fresh: Boolean, changes: MutableList<WorldChange>) {
        if (room.roomId != followed) return
        // On a new connection, and when it's first followed, this is the last of the chat rather than what's new
        val missed = answer["limited"].isTrue() && !followedIsNew && !answer["unstable_expanded_timeline"].isTrue()
        followedIsNew = false
        if (fresh || missed) {
            changes += WorldChange.Reset(room)
            return
        }
        (answer["timeline"] as? JsonArray).orEmpty().forEach { value ->
            val event = value as? JsonObject ?: return@forEach
            val id = event["event_id"].textOrNull() ?: return@forEach
            if (room.markSeen(id) && "state_key" !in event && canSeeTimeline(event["type"].textOrNull())) {
                changes += WorldChange.Timeline(room, withRoomId(event, room.roomId))
            }
        }
    }

    /** The event, when it isn't the one that was already there. */
    fun put(room: WorldRoom, value: JsonElement): JsonObject? {
        val event = value as? JsonObject ?: return null
        val type = event["type"].textOrNull() ?: return null
        val key = event["state_key"].textOrNull() ?: return null
        val old = room.state[type to key]
        val id = event["event_id"].textOrNull()
        if (old != null && id != null && old["event_id"].textOrNull() == id) return null
        return withRoomId(event, room.roomId).also { room.state[type to key] = it }
    }

    private fun remove(roomId: String, changes: MutableList<WorldChange>) {
        val room = rooms.remove(roomId) ?: return
        if (followed == roomId) followed = null
        changes += WorldChange.Gone(roomId, room.type == WORLD_TYPE)
    }

    private fun withRoomId(event: JsonObject, roomId: String): JsonObject = JsonObject(event + ("room_id" to JsonPrimitive(roomId)))

    companion object {
        /** The request for a sync of the user's worlds, and nothing of their messages to devices or keys. */
        fun request(followed: String?, spaceId: String?, range: Int): JsonObject = buildJsonObject {
            fun state(types: Collection<String>, allMembers: Boolean) = JsonArray(
                types.map { type ->
                    JsonArray(listOf(JsonPrimitive(type), JsonPrimitive(if (type == "m.room.member" && !allMembers) "\$ME" else "*")))
                }
            )
            put("conn_id", CONNECTION)
            put(
                "lists",
                buildJsonObject {
                    put(
                        "worlds",
                        buildJsonObject {
                            put("ranges", JsonArray(listOf(JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(range))))))
                            put("filters", buildJsonObject { put("room_types", JsonArray(listOf(JsonPrimitive(WORLD_TYPE)))) })
                            put("required_state", state(READABLE_STATE, allMembers = false))
                            put("timeline_limit", 1)
                        }
                    )
                }
            )
            put(
                "room_subscriptions",
                buildJsonObject {
                    // Its kind is checked when it comes, by its own state
                    spaceId?.let { id ->
                        put(
                            id,
                            buildJsonObject {
                                put("required_state", state(READABLE_SPACE_STATE + "m.room.encryption", allMembers = false))
                                put("timeline_limit", 1)
                            }
                        )
                    }
                    followed?.let { id ->
                        put(
                            id,
                            buildJsonObject {
                                put("required_state", state(READABLE_STATE, allMembers = true))
                                put("timeline_limit", TIMELINE_LENGTH)
                            }
                        )
                    }
                }
            )
            put(
                "extensions",
                buildJsonObject {
                    val none = JsonArray(emptyList())
                    put(
                        "account_data",
                        buildJsonObject {
                            put("enabled", true)
                            put("lists", none)
                            put("rooms", none)
                        }
                    )
                    put(
                        "typing",
                        buildJsonObject {
                            put("enabled", true)
                            put("lists", none)
                            put("rooms", JsonArray(listOfNotNull(followed?.let(::JsonPrimitive))))
                        }
                    )
                }
            )
        }

        const val TIMELINE_LENGTH = 30

        /** Haven's own sync has others: each has a place in the stream of its own. */
        private const val CONNECTION = "haven-worlds"
    }
}
