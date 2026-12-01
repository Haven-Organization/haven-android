/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress

internal fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

internal fun refused(block: () -> Unit) {
    assertThrows(RelayException::class.java) { block() }
}

/** The same as Haven Desktop's policy.test.ts. */
class WorldPolicyTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun chat(text: String) = chatContent(Json.parseToJsonElement(text), { it == "\$here" }, { it == "@friend:example.org" })

    private fun s(text: String) = JsonPrimitive(text)

    @Test
    fun `takes only IDs that can't be parts of other paths`() {
        assertThat(roomIdOf(s("!abc:example.org"))).isEqualTo("!abc:example.org")
        val bad = listOf("abc", "!", "!a/../../account", "!a?x", "!a#b", "!a b", "!a\\b", "!a‮b:c", "!a​:c", "!a:b\n", "").map(::s)
        for (id in bad + JsonPrimitive(1) + null) refused { roomIdOf(id) }
        refused { aliasOrRoomIdOf(s("../x")) }
        assertThat(mxcOf(s("mxc://example.org/abc_-1"))).isNotEmpty()
        for (mxc in listOf("mxc://example.org/../x", "mxc://../config", "https://example.org/a", "mxc://a/b/c")) refused { mxcOf(s(mxc)) }
        assertThrows(IllegalArgumentException::class.java) { pathOf(listOf("rooms", "..")) }
        assertThat(pathOf(listOf("a/b", "c?d#e", "!x:y", ""))).isEqualTo("/a%2Fb/c%3Fd%23e/%21x%3Ay/")
    }

    @Test
    fun `shows only world state and chat`() {
        assertThat(canSeeState(RoomKind.World, WORLD_TYPE)).isTrue()
        for (type in listOf("m.room.server_acl", "im.vector.modular.widgets", "m.room.encrypted", "m.space.child")) {
            assertThat(canSeeState(RoomKind.World, type)).isFalse()
        }
        assertThat(canSeeState(RoomKind.Space, "m.space.child")).isTrue()
        assertThat(canSeeState(RoomKind.Space, WORLD_TYPE)).isFalse()
        assertThat(canSeeTimeline("m.room.message")).isTrue()
        assertThat(canSeeTimeline("m.room.encrypted")).isFalse()
        assertThat(canSeeTimeline(null)).isFalse()
    }

    @Test
    fun `hands over only the fields it names`() {
        val event = visibleEvent(
            json(
                """{"type": "m.room.member", "state_key": "@a:b", "extra": 1,
                "content": {"membership": "join", "displayname": "A", "third_party_invite": {}, "join_authorised_via_users_server": "x"},
                "unsigned": {"age": 5, "prev_content": {"secret": 1}}}"""
            )
        )
        assertThat(event).isEqualTo(
            json("""{"type": "m.room.member", "state_key": "@a:b", "content": {"membership": "join", "displayname": "A"}, "unsigned": {"age": 5}}""")
        )
    }

    @Test
    fun `keeps messages to their named fields, this room and its members`() {
        assertThat(chat("""{"msgtype": "m.text", "body": "hi @room", "extra": 1}"""))
            .isEqualTo(json("""{"msgtype": "m.text", "body": "hi @room", "m.mentions": {}}"""))
        assertThat(
            chat("""{"msgtype": "m.text", "body": "hi", "m.mentions": {"room": true, "user_ids": ["@friend:example.org", "@else:example.org"]}}""")["m.mentions"]
        ).isEqualTo(json("""{"user_ids": ["@friend:example.org"]}"""))
        assertThat(chat("""{"msgtype": "m.text", "body": "x", "m.relates_to": {"m.in_reply_to": {"event_id": "${'$'}here"}}}""")["m.relates_to"])
            .isEqualTo(json("""{"m.in_reply_to": {"event_id": "${'$'}here"}}"""))
        for (content in listOf(
            """{"msgtype": "m.key.verification.request", "body": "x"}""",
            """{"msgtype": "m.text"}""",
            """{"msgtype": "m.image", "body": "x", "url": "https://example.org/x"}""",
            """{"msgtype": "m.text", "body": "x", "m.relates_to": {"rel_type": "m.replace", "event_id": "${'$'}elsewhere"}}""",
            """{"msgtype": "m.text", "body": "x", "m.relates_to": {"m.in_reply_to": {"event_id": 1}}}""",
            "\"text\"",
        )) {
            refused { chat(content) }
        }
    }

    @Test
    fun `has no account data but Buzzar's`() {
        assertThat(accountDataTypeOf(s("software.haven.world.items"))).isNotEmpty()
        for (type in listOf(
            "m.direct",
            "m.secret_storage.default_key",
            "m.cross_signing.master",
            "m.push_rules",
            "m.ignored_user_list",
            "software.haven.app_settings",
            "software.haven.apps.widgets",
        )) {
            refused { accountDataTypeOf(s(type)) }
        }
    }

    @Test
    fun `changes only a world's own state`() {
        assertThat(stateRule(WORLD_TYPE, "")).isEqualTo(StateRule.Edit)
        assertThat(stateRule("m.room.power_levels", "")).isEqualTo(StateRule.Ask)
        assertThat(stateRule("m.policy.rule.user", "rule:@a:b")).isEqualTo(StateRule.Ask)
        for ((type, key) in listOf(
            "m.room.member" to "@a:b",
            "m.room.server_acl" to "",
            "m.room.encryption" to "",
            "m.room.tombstone" to "",
            "m.space.child" to "!a:b",
            "im.vector.modular.widgets" to "x",
            "toString" to "",
            WORLD_TYPE to "other",
        )) {
            refused { stateRule(type, key) }
        }
        assertThat(joinRulesContent(json("""{"join_rule": "public", "x": 1}""")).content).isEqualTo(json("""{"join_rule": "public"}"""))
        val restricted = joinRulesContent(json("""{"join_rule": "restricted", "allow": [{"type": "m.room_membership", "room_id": "!a:b", "x": 1}]}"""))
        assertThat(restricted.content).isEqualTo(json("""{"join_rule": "restricted", "allow": [{"type": "m.room_membership", "room_id": "!a:b"}]}"""))
        assertThat(restricted.allowedRooms).containsExactly("!a:b")
        refused { joinRulesContent(json("""{"join_rule": "restricted", "allow": [{"type": "x"}]}""")) }
        refused { joinRulesContent(json("""{"join_rule": "restricted"}""")) }
        refused { joinRulesContent(json("""{"join_rule": "knock"}""")) }
    }

    @Test
    fun `says every change of permissions, and lowers no admin`() {
        val before = json("""{"users": {"@me:b": 100, "@admin:b": 100, "@mod:b": 50}, "events": {"x": 50}, "ban": 50, "historical": 100}""")
        fun change(after: String) = powerLevelChanges(before, JsonObject(before + json(after)), "@me:b").lines
        fun users(more: String) = """{"users": {"@me:b": 100, "@admin:b": 100, "@mod:b": 50, $more}}"""
        assertThat(change(users("\"@new:b\": 50"))).containsExactly("@new:b: 0 → 50")
        assertThat(change("""{"events": {"x": 0}, "ban": 0}""")).containsExactly("ban: 50 → 0", "“x”: 50 → 0").inOrder()
        for (after in listOf(
            users("\"@me:b\": 0"),
            users("\"@admin:b\": 0"),
            // Left out altogether is lowering too
            """{"users": {"@me:b": 100}}""",
            users("\"@new:b\": \"100\""),
            users("\"@new:b\": 50.5"),
            users("\"@new:b\": 1e9"),
            users("\"@new:b\": {}"),
            users("\"@new:b\": null"),
            users("\"@new:b\\n@mod:b\": 100"),
            users("\"@n\\u202eew:b\": 100"),
            """{"users_default": 100}""",
            """{"users": null}""",
            """{"surprise": 1}""",
            """{"historical": 0}""",
            users((0..12).joinToString { "\"@u$it:b\": 1" }),
        )) {
            refused { change(after) }
        }
    }

    @Test
    fun `keeps permissions it doesn't know, and leaves text levels alone`() {
        val before = json("""{"users": {"@me:b": 100}, "historical": 100}""")
        val next = powerLevelChanges(before, JsonObject(before + json("""{"ban": 60}""")), "@me:b").content
        assertThat(next["historical"]).isEqualTo(JsonPrimitive(100))
        val old = json("""{"users": {"@me:b": "100"}}""")
        refused { powerLevelChanges(old, JsonObject(old + json("""{"ban": 60}""")), "@me:b") }
    }

    @Test
    fun `takes nothing too big, too deep or that isn't JSON`() {
        checkPlain(json("""{"a": [1, -2.5, "x", null, {"b": true}]}"""))
        refused { checkPlain(json("""{"a": "${"x".repeat(300_000)}"}""")) }
        refused { checkPlain(json("""{"__proto__": {"x": 1}}""")) }
        refused { checkPlain(json("""{"a": 1e999}""")) }
        // Half a character is shown as one thing and sent as another
        checkPlain(json("""{"a": "\ud83d\ude00"}"""))
        for (half in listOf("\\ud800", "\\ude00", "\\ude00\\ud83d", "x\\ud83dx")) {
            refused { checkPlain(json("""{"a": "$half"}""")) }
            refused { checkPlain(json("""{"$half": 1}""")) }
        }
        var deep: JsonElement = JsonPrimitive(1)
        repeat(50) { deep = JsonArray(listOf(deep)) }
        refused { checkPlain(deep) }
    }

    @Test
    fun `quotes others' text on one short line`() {
        assertThat(quoted("a\n\nb‮c​d e")).isEqualTo("“a b c d e”")
        assertThat(quoted("say \"hi\"”")).isEqualTo("“say 'hi''”")
        assertThat(quoted("x".repeat(100))).isEqualTo("“${"x".repeat(60)}…”")
        assertThat(quoted("😀".repeat(61))).isEqualTo("“${"😀".repeat(60)}…”")
        assertThat(quoted(null)).isEqualTo("“”")
        assertThat(userIdOf("@a.b_c=-+:example.org")).isNotEmpty()
        for (id in listOf("@a\n:b", "@‮a:b", "@a:b/c", "a:b", "@a:b\n")) refused { userIdOf(id) }
    }

    @Test
    fun `keeps a ban rule under its own key`() {
        val rule = json("""{"entity": "@x:b", "recommendation": "m.ban", "extra": 1}""")
        assertThat(policyRuleContent(rule, "rule:@x:b")).isEqualTo(json("""{"entity": "@x:b", "recommendation": "m.ban"}"""))
        assertThat(policyRuleContent(json("{}"), "rule:@x:b")).isEmpty()
        refused { policyRuleContent(rule, "rule:@evil:b") }
        refused { policyRuleContent(JsonObject(rule + json("""{"recommendation": "x"}""")), "rule:@x:b") }
    }

    @Test
    fun `makes nothing but worlds`() {
        val scene = """{"type": "$WORLD_TYPE", "content": {"scene_url": "mxc://a/b"}}"""
        val world = newWorld(json("""{"name": "W", "initial_state": [$scene], "power_levels": {"users": {"@x:y": 100}, "ban": 100}}"""))
        assertThat(world.name).isEqualTo("W")
        assertThat(world.topic).isNull()
        assertThat(world.alias).isNull()
        assertThat(world.isPublic).isFalse()
        assertThat(world.initialState).containsExactly(json("""{"type": "$WORLD_TYPE", "state_key": "", "content": {"scene_url": "mxc://a/b"}}"""))
        assertThat(world.powerLevels).isEqualTo(json("""{"ban": 100}"""))
        for (levels in listOf(
            """{"ban": 0}""",
            """{"state_default": 0}""",
            """{"events": {"m.room.power_levels": 0}}""",
            """{"events": {"m.room.join_rules": 0}}""",
            """{"kick": "50"}""",
        )) {
            refused { newWorld(json("""{"name": "W", "initial_state": [$scene], "power_levels": $levels}""")) }
        }
        refused { newWorld(json("""{"name": "W"}""")) }
        for (type in listOf("m.room.encryption", "m.room.join_rules", "m.room.member")) {
            refused { newWorld(json("""{"name": "W", "initial_state": [$scene, {"type": "$type", "content": {}}]}""")) }
        }
    }

    @Test
    fun `keeps calls to this device's own membership`() {
        assertThat(callMemberKey("@me:b", "DEV", s("main"))).isEqualTo("_@me:b_DEV_software.haven.worldmain")
        refused { callMemberKey("@me:b", "DEV", s("x/../y")) }
        assertThat(liveKitRoomName("!r:b", s("main"))).isEqualTo("!r:b")
        assertThat(liveKitRoomName("!r:b", s("two"))).isEqualTo("!r:b|two")
        assertThat(callMemberContent(json("{}"), "DEV")).isEmpty()
        refused { callMemberContent(json("""{"application": "m.call", "device_id": "DEV"}"""), "DEV") }
        refused { callMemberContent(json("""{"application": "software.haven.world", "device_id": "X"}"""), "DEV") }
    }

    @Test
    fun `knows LiveKit services, and which are on the user's own network`() {
        assertThat(liveKitServiceOf(s("https://rtc.example.org/jwt/"))).isEqualTo("https://rtc.example.org/jwt")
        assertThat(liveKitServiceOf(s("https://RTC.example.org:443"))).isEqualTo("https://rtc.example.org")
        for (url in listOf("http://a.org", "https://u@a.org", "https://a.org/?x", "https://a.org/#x", "https://a.org/../x", "nope", "https://a b.org")) {
            assertThat(liveKitServiceOf(s(url))).isNull()
        }
        val content = json("""{"foci_preferred": [{"type": "livekit", "livekit_service_url": "https://rtc.example.org/"}]}""")
        assertThat(saysLiveKitService(content, "https://rtc.example.org")).isTrue()
        assertThat(saysLiveKitService(content, "https://evil.example")).isFalse()
        assertThat(isPublicHost("https://rtc.example.org/x")).isTrue()
        for (host in listOf(
            "localhost", "router", "router.", "nas.local", "nas.local.", "10.0.0.1", "[::1]", "0x7f.1", "x.internal", "a.home.arpa", "a.LAN", "x.localhost",
        )) {
            assertThat(isPublicHost("https://$host/")).isFalse()
        }
        for (address in listOf(
            "127.0.0.1", "10.1.2.3", "192.168.1.1", "172.16.0.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1", "255.255.255.255",
            "::1", "fe80::1", "fd00::1", "::ffff:10.0.0.1", "64:ff9b::a00:1", "64:ff9b:1::101:101", "2002:a00:1::", "::",
        )) {
            assertThat(isPrivateAddress(InetAddress.getByName(address))).isTrue()
        }
        for (address in listOf("1.1.1.1", "203.0.114.5", "2606:4700::1111", "64:ff9b::101:101")) {
            assertThat(isPrivateAddress(InetAddress.getByName(address))).isFalse()
        }
    }

    @Test
    fun `limits how often`() {
        var now = 0L
        val limit = RateLimit { now }
        limit.take("a", 2)
        limit.take("a", 2)
        limit.take("b", 2)
        refused { limit.take("a", 2) }
        now = 30_000
        limit.take("a", 2)
        refused { limit.take("a", 2) }
    }

    @Test
    fun `carries files whole`() {
        val media = WorldMediaCache(folder.newFolder()).put("a", "image/png", byteArrayOf(1, 2, 3).inputStream(), 10)!!
        val frame = RelayFrame.decode(RelayFrame.encode(json("""{"id": 1}"""), media))!!
        assertThat(frame.header).isEqualTo(json("""{"id": 1}"""))
        assertThat(frame.data.bytes.drop(frame.data.offset)).isEqualTo(listOf<Byte>(1, 2, 3))
        assertThat(frame.data.size).isEqualTo(3)
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0, 0, 0, 9, 1), byteArrayOf(-1, -1, -1, -1, 1), byteArrayOf(0, 0, 0, 1, '1'.code.toByte()))) {
            assertThat(RelayFrame.decode(bytes)).isNull()
        }
    }
}
