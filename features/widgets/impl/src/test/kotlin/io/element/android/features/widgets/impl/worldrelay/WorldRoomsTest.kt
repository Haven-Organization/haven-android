/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import org.junit.Test

private const val ME = "@me:example.org"
private const val WORLD = "!world:example.org"

class WorldRoomsTest {
    private val rooms = WorldRooms(ME)

    private fun event(type: String, key: String, content: String, id: String = "\$$type$key", sender: String = ME) =
        """{"type": "$type", "state_key": "$key", "content": $content, "event_id": "$id", "sender": "$sender"}"""

    private val joined = event("m.room.create", "", """{"type": "$WORLD_TYPE"}""", sender = "@maker:example.org") + "," +
        event("m.room.member", ME, """{"membership": "join"}""")

    private fun message(id: String) = """{"type": "m.room.message", "event_id": "$id", "content": {"body": "x"}, "sender": "@a:b"}"""

    private fun apply(room: String, fresh: Boolean = false, extensions: String = "{}") =
        rooms.apply(json("""{"rooms": {"$WORLD": $room}, "extensions": $extensions}"""), fresh)

    @Test
    fun `asks for nothing of messages to devices, keys or other rooms`() {
        val request = WorldRooms.request(WORLD, "!space:example.org", 199)
        assertThat((request["extensions"] as JsonObject).keys).containsExactly("account_data", "typing")
        assertThat(request["room_subscriptions"].toString()).contains(WORLD)
        val lists = request["lists"] as JsonObject
        assertThat(lists.keys).containsExactly("worlds")
        assertThat((lists["worlds"] as JsonObject)["filters"]).isEqualTo(json("""{"room_types": ["$WORLD_TYPE"]}"""))
        assertThat(request.toString()).doesNotContain("server_acl")
    }

    @Test
    fun `keeps up with a world, saying each change once`() {
        val first = apply("""{"required_state": [$joined]}""", fresh = true)
        assertThat(first.single()).isInstanceOf(WorldChange.Room::class.java)
        val room = rooms.rooms.getValue(WORLD)
        assertThat(rooms.kindOf(room)).isEqualTo(RoomKind.World)
        val name = event("m.room.name", "", """{"name": "New"}""", id = "\$n")
        assertThat((apply("""{"required_state": [$name]}""").single() as WorldChange.State).event["event_id"].textOrNull()).isEqualTo("\$n")
        assertThat(apply("""{"required_state": [$name]}""")).isEmpty()
        assertThat(room.name).isEqualTo("New")
        // Encrypted from then on: no longer one
        apply("""{"required_state": [${event("m.room.encryption", "", "{}")}]}""")
        assertThat(rooms.kindOf(room)).isNull()
    }

    @Test
    fun `passes on the chat of the world followed alone, and what was missed`() {
        apply("""{"required_state": [$joined]}""", fresh = true)
        assertThat(apply("""{"timeline": [${message("\$1")}]}""")).isEmpty()
        val room = rooms.rooms.getValue(WORLD)
        room.markSeen("\$2")
        rooms.followed = WORLD
        // The first answer once followed is the last of the chat, some of which was read already
        val changes = apply("""{"limited": true, "timeline": [${message("\$2")}, ${message("\$3")}]}""")
        assertThat((changes.single() as WorldChange.Timeline).event["event_id"].textOrNull()).isEqualTo("\$3")
        assertThat(apply("""{"limited": true, "timeline": [${message("\$9")}]}""").single()).isInstanceOf(WorldChange.Reset::class.java)
        assertThat(apply("""{"timeline": [${event("m.room.topic", "", "{}")}]}""")).isEmpty()
    }

    @Test
    fun `knows when a world is left, and what's gone after starting again`() {
        apply("""{"required_state": [$joined]}""", fresh = true)
        val left = apply("""{"required_state": [${event("m.room.member", ME, """{"membership": "leave"}""", id = "\$l")}]}""")
        assertThat(left.single()).isEqualTo(WorldChange.Gone(WORLD, true))
        assertThat(rooms.rooms).isEmpty()
        apply("""{"required_state": [$joined]}""", fresh = true)
        assertThat(rooms.apply(json("""{"rooms": {}}"""), fresh = true).single()).isEqualTo(WorldChange.Gone(WORLD, true))
    }

    @Test
    fun `knows invites by what they say of themselves, until joined`() {
        val create = event("m.room.create", "", """{"type": "$WORLD_TYPE"}""")
        // A room knocked on comes the same way
        fun member(membership: String) = event("m.room.member", ME, """{"membership": "$membership"}""")
        apply("""{"invite_state": [$create, ${member("knock")}]}""", fresh = true)
        assertThat(rooms.rooms).isEmpty()
        apply("""{"invite_state": [$create, ${member("invite")}]}""", fresh = true)
        val room = rooms.rooms.getValue(WORLD)
        assertThat(room.membership).isEqualTo("invite")
        apply("""{"required_state": [$joined], "initial": true}""")
        assertThat(room.membership).isEqualTo("join")
        assertThat(room.creator).isEqualTo("@maker:example.org")
    }

    @Test
    fun `keeps no account data but Buzzar's, and only the user's own space`() {
        val data = """{"account_data": {"global": [
            {"type": "m.direct", "content": {"@a:b": []}},
            {"type": "m.ignored_user_list", "content": {"ignored_users": {"@bad:b": {}}}},
            {"type": "$SPACE_POINTER", "content": {"room_id": "$WORLD"}}]}}"""
        fun space(sender: String) = """{"required_state": [${event("m.room.create", "", """{"type": "m.space"}""", sender = sender)},
            ${event("m.room.member", ME, """{"membership": "join"}""")}]}"""
        apply(space("@other:example.org"), fresh = true, extensions = data)
        assertThat(rooms.accountData.keys).containsExactly(SPACE_POINTER)
        assertThat(rooms.ignored).containsExactly("@bad:b")
        assertThat(rooms.kindOf(rooms.rooms.getValue(WORLD))).isNull()
        apply(space(ME), fresh = true)
        assertThat(rooms.kindOf(rooms.rooms.getValue(WORLD))).isEqualTo(RoomKind.Space)
    }
}
