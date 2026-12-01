/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import java.io.File

private const val ME = "@me:example.org"
private const val FRIEND = "@friend:example.org"
private const val WORLD = "!world:example.org"
private const val SECRET = "!encrypted:example.org"
private const val SPACE = "!space:example.org"
private const val OTHER_SPACE = "!otherspace:example.org"
private const val CHAT = "!chat:example.org"
private const val NEW = "!new:example.org"
private const val CALL_KEY = "_${ME}_DEV_software.haven.worldmain"

internal class FakeServer : WorldServer {
    class Call(val method: String, val path: String, val query: List<Pair<String, String>>, val body: JsonElement?)

    override val userId = ME
    override val deviceId = "DEV"
    override val domain = "example.org"
    override val displayName: String? = "Me"
    override val avatarUrl: String? = null
    val calls = ArrayList<Call>()
    val answers = HashMap<String, () -> JsonObject>()
    val blocked = ArrayList<Pair<String, Boolean>>()
    val passes = ArrayList<Triple<String, JsonObject, Boolean>>()
    var beforePut: suspend (String) -> Unit = {}

    fun called(method: String, start: String) = calls.filter { it.method == method && it.path.startsWith(start) }

    fun answer(method: String, path: String, json: String) {
        answers["$method $path"] = { json(json) }
    }

    fun fail(method: String, path: String, status: Int, errcode: String) {
        answers["$method $path"] = { throw ServerException(status, errcode, "no") }
    }

    override suspend fun call(method: String, path: List<String>, query: List<Pair<String, String>>, body: JsonElement?, timeoutMs: Long?): JsonObject {
        val short = path.joinToString("/").removePrefix("_matrix/client/")
        calls += Call(method, short, query, body)
        if (method == "PUT") beforePut(short)
        val answer = answers["$method $short"]
        if (answer != null) return answer()
        if (method == "GET") throw ServerException(404, "M_NOT_FOUND", "no")
        return json("""{"event_id": "${'$'}s"}""")
    }

    override suspend fun download(path: List<String>, query: List<Pair<String, String>>, maxBytes: Long) = Media(File("none"), "image/png", 1, 0)

    override suspend fun upload(data: RelayData, name: String?, type: String) = "mxc://example.org/up"

    override suspend fun wellKnown() =
        json("""{"org.matrix.msc4143.rtc_foci": [{"type": "livekit", "livekit_service_url": "https://rtc.example.org/jwt"}]}""")

    override suspend fun liveKitPass(address: String, body: JsonObject, trusted: Boolean): LiveKitReply {
        passes += Triple(address, body, trusted)
        return LiveKitReply(200, """{"url": "wss://rtc.example.org", "jwt": "pass", "extra": "x"}""")
    }

    override suspend fun setBlocked(userId: String, blocked: Boolean) {
        this.blocked += userId to blocked
    }
}

/** The same as Haven Desktop's relay.test.ts. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorldRelayTest {
    private val server = FakeServer()
    private val rooms = WorldRooms(ME)
    private var answer = true
    private val asked = ArrayList<RelayQuestion>()
    private val pushed = ArrayList<JsonObject>()
    private var record = RelayRecord()

    private fun state(type: String, key: String, content: String, sender: String = ME) =
        """{"type": "$type", "state_key": "$key", "content": $content, "event_id": "${'$'}$type$key", "sender": "$sender"}"""

    private fun roomState(type: String?, encrypted: Boolean = false, own: Boolean = false, joinRule: String = "public", level: Int = 0) = listOfNotNull(
        state("m.room.create", "", if (type == null) "{}" else """{"type": "$type"}""", if (own) ME else "@maker:example.org"),
        state("m.room.name", "", """{"name": "Somewhere"}"""),
        state("m.room.server_acl", "", """{"deny": ["secret"]}"""),
        state("m.room.join_rules", "", """{"join_rule": "$joinRule"}"""),
        state("m.room.member", ME, """{"membership": "join"}"""),
        state("m.room.member", FRIEND, """{"membership": "join"}""", FRIEND),
        state("m.room.power_levels", "", """{"users": {"$ME": $level}}"""),
        state(CALL_MEMBER_TYPE, "_x", """{"foci_preferred": [{"type": "livekit", "livekit_service_url": "https://rtc.elsewhere.example"}]}""", FRIEND),
        state(CALL_MEMBER_TYPE, "_me", """{"foci_preferred": [{"type": "livekit", "livekit_service_url": "https://self-made.example"}]}"""),
        state("m.room.encryption", "", "{}").takeIf { encrypted },
    ).joinToString(",", prefix = """{"joined_count": 2, "required_state": [""", postfix = "]}")

    private fun sync(vararg more: Pair<String, String>, fresh: Boolean = false, accountData: String = "") = rooms.apply(
        json(
            """{"rooms": {${more.joinToString(",") { (id, room) -> "\"$id\": $room" }}},
            "extensions": {"account_data": {"global": [$accountData]}}}"""
        ),
        fresh,
    )

    private fun start(world: String = roomState(WORLD_TYPE)) {
        sync(
            WORLD to world,
            SECRET to roomState(WORLD_TYPE, encrypted = true),
            SPACE to roomState("m.space", own = true),
            OTHER_SPACE to roomState("m.space"),
            fresh = true,
            accountData = """{"type": "software.haven.world.items", "content": {"of": "items"}}, {"type": "m.direct", "content": {"secret": 1}},
                {"type": "$SPACE_POINTER", "content": {"room_id": "$SPACE"}}""",
        )
        server.answer(
            "GET",
            "v3/rooms/$WORLD/members",
            """{"chunk": [${state("m.room.member", ME, """{"membership": "join"}""")}, ${state("m.room.member", FRIEND, """{"membership": "join"}""", FRIEND)}]}""",
        )
        server.answer(
            "GET",
            "v3/rooms/$WORLD/messages",
            """{"end": "t", "chunk": [{"type": "m.room.encrypted", "event_id": "${'$'}2", "content": {}, "sender": "$FRIEND"},
                {"type": "m.room.message", "event_id": "${'$'}1", "content": {"body": "hi"}, "sender": "$FRIEND"}]}""",
        )
        server.answer("GET", "versions", """{"unstable_features": {"org.matrix.msc4140": true}}""")
        server.answer(
            "GET",
            "v3/capabilities",
            """{"capabilities": {"org.matrix.msc4140.delayed_events": {"max_delay_ms": 5000, "secret": 1}}}""",
        )
        server.answer("GET", "v3/rooms/$WORLD/state/m.room.power_levels/", """{"users": {"$ME": 100}}""")
        server.answer("GET", "v3/rooms/$WORLD/state/m.room.member/$ME", """{"membership": "join", "displayname": "Me", "other": 1}""")
    }

    private fun TestScope.relay(world: String = roomState(WORLD_TYPE)): WorldRelay {
        if (rooms.rooms.isEmpty()) start(world)
        return WorldRelay(
            server = server,
            rooms = rooms,
            record = record,
            appName = "Buzzar",
            scope = this,
            lastingScope = this,
            ask = {
                asked += it
                RelayAnswer(answer)
            },
            push = { pushed += it },
        )
    }

    private suspend fun WorldRelay.call(action: String, params: String = "{}"): JsonObject = run(action, json(params)).json

    private suspend fun WorldRelay.refuses(action: String, params: String = "{}"): RelayException = try {
        call(action, params)
        throw AssertionError("$action wasn't refused")
    } catch (e: RelayException) {
        e
    }

    private fun room(id: String) = """"room_id": "$id""""

    @Test
    fun `refuses anything that isn't an action`() = runTest {
        val relay = relay()
        for (action in listOf("toString", "constructor", "GET /account", "", "__proto__")) {
            assertThat(relay.refuses(action).message).isEqualTo("Not allowed")
        }
    }

    @Test
    fun `shows worlds and the Buzzar space, and no other room or account data`() = runTest {
        val session = relay().call("session")
        assertThat((session["rooms"] as JsonArray).map { (it as JsonObject)["room_id"].textOrNull() }).containsExactly(WORLD, SPACE)
        assertThat((session["account_data"] as JsonArray).map { (it as JsonObject)["type"].textOrNull() })
            .containsExactly("software.haven.world.items", SPACE_POINTER)
        for (hidden in listOf(SECRET, OTHER_SPACE, "server_acl", "secret")) assertThat(session.toString()).doesNotContain(hidden)
        assertThat(session["delayed_events"].isTrue()).isTrue()
        assertThat(session["delayed_events_capability"]).isEqualTo(json("""{"max_delay_ms": 5000}"""))
    }

    @Test
    fun `works in worlds only`() = runTest {
        val relay = relay()
        for (id in listOf(CHAT, SECRET, SPACE, "!unknown:example.org")) {
            relay.refuses("world.enter", "{${room(id)}}")
            relay.refuses("world.members", "{${room(id)}}")
            relay.refuses("world.set_state", """{${room(id)}, "type": "m.room.name", "state_key": "", "content": {}}""")
            relay.refuses("world.kick", """{${room(id)}, "user_id": "$FRIEND"}""")
            relay.refuses("world.leave", "{${room(id)}}")
        }
        assertThat(asked).isEmpty()
        assertThat(server.calls).isEmpty()
    }

    @Test
    fun `reads and writes chat only in the world it's in`() = runTest {
        val relay = relay()
        val message = """{${room(WORLD)}, "txn_id": "1", "content": {"msgtype": "m.text", "body": "hi"}}"""
        relay.refuses("chat.send", message)
        val entered = relay.call("world.enter", "{${room(WORLD)}}")
        assertThat((entered["timeline"] as JsonArray).map { (it as JsonObject)["type"].textOrNull() }).containsExactly("m.room.message")
        assertThat(entered["prev_batch"].textOrNull()).isEqualTo("t")
        relay.call("chat.send", message)
        assertThat(server.called("PUT", "v3/rooms/$WORLD/send/").single().path).isEqualTo("v3/rooms/$WORLD/send/m.room.message/relay1")
        relay.call("world.enter", """{"room_id": null}""")
        relay.refuses("chat.send", message)
        assertThat(asked).isEmpty()
    }

    @Test
    fun `asks before sending what a script wrote`() = runTest {
        val relay = relay()
        relay.call("world.enter", "{${room(WORLD)}}")
        answer = false
        val content = """{"msgtype": "m.text", "body": "hi", "software.haven.world.via_script": {"world": "$WORLD"}}"""
        assertThat(relay.refuses("chat.send", """{${room(WORLD)}, "txn_id": "1", "content": $content}""").message).isEqualTo("You said no")
        assertThat(server.called("PUT", "")).isEmpty()
    }

    @Test
    fun `passes on only what it may see`() = runTest {
        val relay = relay()
        relay.call("world.enter", "{${room(WORLD)}}")
        fun change(id: String, type: String) = """{"required_state": [${state(type, "", """{"name": "x"}""").replace("${'$'}$type", "${'$'}new$type")}]}"""
        relay.onChanges(sync(WORLD to change(WORLD, "m.room.server_acl"), SECRET to change(SECRET, "m.room.name"), accountData = """{"type": "m.direct", "content": {}}"""))
        assertThat(pushed).isEmpty()
        val chat = """{"timeline": [{"type": "m.room.message", "event_id": "${'$'}x", "content": {"body": "x"}, "sender": "$FRIEND"}]}"""
        relay.onChanges(sync(SECRET to chat))
        assertThat(pushed).isEmpty()
        relay.onChanges(sync(WORLD to change(WORLD, "m.room.name")))
        relay.onChanges(sync(WORLD to chat))
        assertThat(pushed.map { it["kind"].textOrNull() }).containsExactly("state", "timeline").inOrder()
        relay.stop()
        relay.onChanges(sync(WORLD to change(WORLD, "m.room.topic")))
        assertThat(pushed).hasSize(2)
        assertThat(relay.refuses("session").message).isEqualTo("Not connected")
    }

    private fun summary(target: String, json: String) = server.answer("GET", "v1/room_summary/$target", json)

    @Test
    fun `never joins a room that isn't a world, and asks about ones that are`() = runTest {
        val relay = relay()
        summary("#chat:example.org", """{"room_id": "$NEW", "join_rule": "public"}""")
        assertThat(relay.refuses("world.join", """{"room": "#chat:example.org"}""").message).contains("isn't a world")
        summary("#secret:example.org", """{"room_id": "$NEW", "room_type": "$WORLD_TYPE", "encryption": "m.megolm.v1.aes-sha2"}""")
        assertThat(relay.refuses("world.join", """{"room": "#secret:example.org"}""").message).contains("isn't a world")
        assertThat(server.called("POST", "v3/join")).isEmpty()
        summary("#world:example.org", """{"room_id": "$NEW", "room_type": "$WORLD_TYPE", "join_rule": "public"}""")
        answer = false
        assertThat(relay.refuses("world.join", """{"room": "#world:example.org"}""").message).isEqualTo("You said no")
        assertThat(server.called("POST", "v3/join")).isEmpty()
        answer = true
        server.answer("GET", "v3/rooms/$NEW/state/m.room.create/", """{"type": "$WORLD_TYPE"}""")
        assertThat(relay.call("world.join", """{"room": "#world:example.org"}""")["room_id"].textOrNull()).isEqualTo(NEW)
        assertThat(server.called("POST", "v3/join/$NEW")).hasSize(1)
        assertThat(server.called("POST", "v3/rooms/$NEW/leave")).isEmpty()
        // Already in it, and it's not a world
        summary(CHAT, """{"room_id": "$CHAT", "room_type": "$WORLD_TYPE", "membership": "join"}""")
        server.answer("GET", "v3/rooms/$CHAT/state/m.room.create/", "{}")
        relay.refuses("world.join", """{"room": "$CHAT"}""")
        assertThat(server.called("POST", "v3/join/$CHAT")).isEmpty()
    }

    @Test
    fun `leaves again what turns out not to be a world`() = runTest {
        val relay = relay()
        summary(CHAT, """{"room_id": "$CHAT", "room_type": "$WORLD_TYPE", "join_rule": "public"}""")
        server.answer("GET", "v3/rooms/$CHAT/state/m.room.create/", "{}")
        assertThat(relay.refuses("world.join", """{"room": "$CHAT"}""").message).contains("isn't a world")
        assertThat(server.called("POST", "v3/rooms/$CHAT/leave")).hasSize(1)
        // Nor one that's encrypted
        summary(NEW, """{"room_id": "$NEW", "room_type": "$WORLD_TYPE", "join_rule": "public"}""")
        server.answer("GET", "v3/rooms/$NEW/state/m.room.create/", """{"type": "$WORLD_TYPE"}""")
        server.answer("GET", "v3/rooms/$NEW/state/m.room.encryption/", "{}")
        relay.refuses("world.join", """{"room": "$NEW"}""")
        assertThat(server.called("POST", "v3/rooms/$NEW/leave")).hasSize(1)
        // A summary about another room than the one asked for
        summary("!else:example.org", """{"room_id": "$CHAT", "room_type": "$WORLD_TYPE"}""")
        assertThat(relay.refuses("world.join", """{"room": "!else:example.org"}""").message).contains("can't be found")
    }

    @Test
    fun `asks before leaving a private world, not a public one`() = runTest {
        val relay = relay()
        relay.call("world.leave", "{${room(WORLD)}}")
        assertThat(asked).isEmpty()
        assertThat(server.called("POST", "v3/rooms/$WORLD/leave")).hasSize(1)
        sync(WORLD to """{"required_state": [${state("m.room.join_rules", "", """{"join_rule": "invite"}""").replace("${'$'}m.room", "${'$'}new")}]}""")
        answer = false
        assertThat(relay.refuses("world.leave", "{${room(WORLD)}}").message).isEqualTo("You said no")
        assertThat(server.called("POST", "v3/rooms/$WORLD/leave")).hasSize(1)
    }

    @Test
    fun `asks before leaving a world the user helps run`() = runTest {
        val relay = relay(roomState(WORLD_TYPE, level = 100))
        answer = false
        assertThat(relay.refuses("world.leave", "{${room(WORLD)}}").message).isEqualTo("You said no")
        assertThat(server.called("POST", "")).isEmpty()
    }

    @Test
    fun `asks about editing a world once, and about permissions and bans every time`() = runTest {
        val relay = relay()
        val edit = """{${room(WORLD)}, "type": "$WORLD_TYPE", "state_key": "", "content": {"scene_url": "mxc://a/b"}}"""
        relay.call("world.set_state", edit)
        relay.call("world.set_state", edit)
        assertThat(asked).hasSize(1)
        val permissions = """{${room(WORLD)}, "type": "m.room.power_levels", "state_key": "", "content": {"users": {"$ME": 100, "$FRIEND": 50}}}"""
        relay.call("world.set_state", permissions)
        relay.call("world.set_state", permissions)
        assertThat(asked).hasSize(3)
        assertThat(asked[1].message).contains("$FRIEND: 0 → 50")
        relay.call("world.ban", """{${room(WORLD)}, "user_id": "$FRIEND"}""")
        relay.call("world.kick", """{${room(WORLD)}, "user_id": "$FRIEND"}""")
        assertThat(asked).hasSize(5)
        answer = false
        relay.refuses("world.ban", """{${room(WORLD)}, "user_id": "$FRIEND"}""")
        assertThat(server.called("POST", "v3/rooms/$WORLD/ban")).hasSize(1)
    }

    @Test
    fun `doesn't change permissions that changed while it asked`() = runTest {
        val relay = relay()
        var reads = 0
        server.answers["GET v3/rooms/$WORLD/state/m.room.power_levels/"] = { json("""{"users": {"$ME": 100}, "ban": ${50 + reads++}}""") }
        val permissions = """{${room(WORLD)}, "type": "m.room.power_levels", "state_key": "", "content": {"users": {"$ME": 100}, "ban": 60}}"""
        assertThat(relay.refuses("world.set_state", permissions).message).contains("changed meanwhile")
        assertThat(server.called("PUT", "")).isEmpty()
    }

    @Test
    fun `changes only the avatar in the user's own member event`() = runTest {
        relay().call("world.set_avatar", """{${room(WORLD)}, "avatar": {"url": "mxc://a/b"}, "membership": "leave", "displayname": "Evil"}""")
        val put = server.called("PUT", "").single()
        assertThat(put.path).isEqualTo("v3/rooms/$WORLD/state/m.room.member/$ME")
        assertThat(put.body).isEqualTo(json("""{"membership": "join", "displayname": "Me", "other": 1, "$AVATAR_KEY": {"url": "mxc://a/b"}}"""))
    }

    private val membership = """{"application": "software.haven.world", "device_id": "DEV"}"""

    @Test
    fun `keeps call memberships to this device's, in the world it's in`() = runTest {
        val relay = relay()
        val join = """{${room(WORLD)}, "instance": "main", "content": $membership}"""
        relay.refuses("call.membership", join)
        relay.call("world.enter", "{${room(WORLD)}}")
        relay.call("call.membership", join)
        val put = server.called("PUT", "").single()
        assertThat(put.path).isEqualTo("v3/rooms/$WORLD/state/$CALL_MEMBER_TYPE/$CALL_KEY")
        assertThat(put.body).isEqualTo(json(membership))
        relay.refuses("call.membership", """{${room(WORLD)}, "instance": "main", "content": $membership, "delay": 1000}""")
        relay.refuses("call.delayed", """{"delay_id": "someone-elses", "action": "send"}""")
    }

    @Test
    fun `puts off leaving a call, with either way servers have`() = runTest {
        val relay = relay()
        val leave = """{${room(WORLD)}, "instance": "main", "content": {}, "delay": 5000}"""
        val unstable = "unstable/org.matrix.msc4140"
        server.answers.clear()
        server.answer("GET", "versions", """{"unstable_features": {"org.matrix.msc4140": true}}""")
        relay.call("call.membership", leave)
        val put = server.called("PUT", "").single()
        assertThat(put.path).startsWith("_matrix/client/$unstable/rooms/$WORLD/delayed_event/$CALL_MEMBER_TYPE/".removePrefix("_matrix/client/"))
        assertThat(put.body).isEqualTo(json("""{"delay_ms": 5000, "content": {}, "state_key": "$CALL_KEY"}"""))
        server.calls.clear()
        val old = "v3/rooms/$WORLD/state/$CALL_MEMBER_TYPE/$CALL_KEY"
        server.beforePut = { if ("delayed_event" in it) throw ServerException(404, "M_UNRECOGNIZED", null) }
        server.answer("PUT", old, """{"delay_id": "d1"}""")
        assertThat(relay.call("call.membership", leave)["delay_id"].textOrNull()).isEqualTo("d1")
        assertThat(server.called("PUT", old).single().query).containsExactly("org.matrix.msc4140.delay" to "5000")
        relay.call("call.delayed", """{"delay_id": "d1", "action": "restart"}""")
        relay.call("call.delayed", """{"delay_id": "d1", "action": "cancel"}""")
        relay.refuses("call.delayed", """{"delay_id": "d1", "action": "restart"}""")
        assertThat(server.called("POST", "$unstable/delayed_events/d1/").map { it.path.substringAfterLast('/') }).containsExactly("restart", "cancel").inOrder()
    }

    @Test
    fun `leaves the call when the app goes away, and only then joins again`() = runTest {
        val first = relay()
        val join = """{${room(WORLD)}, "instance": "main", "content": $membership}"""
        first.call("world.enter", "{${room(WORLD)}}")
        first.call("call.membership", join)
        val left = CompletableDeferred<Unit>()
        server.beforePut = { left.await() }
        first.stop()
        runCurrent()
        assertThat(server.called("PUT", "").last().body).isEqualTo(json("{}"))

        val second = relay()
        second.call("world.enter", "{${room(WORLD)}}")
        launch { second.call("call.membership", join) }
        runCurrent()
        assertThat(server.called("PUT", "")).hasSize(2)
        left.complete(Unit)
        runCurrent()
        assertThat(server.called("PUT", "")).hasSize(3)
        // Left by the app itself: nothing more to leave
        second.call("call.membership", """{${room(WORLD)}, "instance": "main", "content": {}}""")
        second.stop()
        runCurrent()
        assertThat(server.called("PUT", "")).hasSize(4)
    }

    @Test
    fun `leaves each world's call, and one that's still being joined`() = runTest {
        val relay = relay()
        val other = "!second:example.org"
        sync(other to roomState(WORLD_TYPE))
        server.answer("GET", "v3/rooms/$other/members", """{"chunk": []}""")
        server.answer("GET", "v3/rooms/$other/messages", """{"chunk": []}""")
        relay.call("world.enter", "{${room(WORLD)}}")
        val joined = CompletableDeferred<Unit>()
        server.beforePut = { joined.await() }
        val joining = launch { runCatching { relay.call("call.membership", """{${room(WORLD)}, "instance": "main", "content": $membership}""") } }
        runCurrent()
        joining.cancel()
        // Leaving another world's call isn't leaving this one's
        launch { runCatching { relay.call("call.membership", """{${room(other)}, "instance": "main", "content": {}}""") } }
        runCurrent()
        relay.stop()
        runCurrent()
        assertThat(server.called("PUT", "v3/rooms/$WORLD/")).hasSize(1)
        joined.complete(Unit)
        runCurrent()
        assertThat(server.called("PUT", "v3/rooms/$WORLD/").map { it.body }).containsExactly(json(membership), json("{}")).inOrder()
    }

    @Test
    fun `logs no room ID that isn't one`() = runTest {
        val relay = relay()
        relay.refuses("world.leave", """{"room_id": "!a:b\n10:00 world.ban"}""")
        assertThat(record.log.single().detail).isNull()
    }

    @Test
    fun `gives a pass for the call and never the OpenID token, asking about other servers`() = runTest {
        val relay = relay()
        server.answer("POST", "v3/user/$ME/openid/request_token", """{"access_token": "openid-secret"}""")
        relay.call("world.enter", "{${room(WORLD)}}")
        val pass = relay.call("call.livekit", """{${room(WORLD)}, "instance": "main"}""")
        assertThat(pass).isEqualTo(json("""{"url": "wss://rtc.example.org", "jwt": "pass", "service": "https://rtc.example.org/jwt"}"""))
        assertThat(asked).isEmpty()
        assertThat(server.passes.single().third).isTrue()

        fun other(service: String) = """{${room(WORLD)}, "instance": "main", "service": "$service"}"""
        answer = false
        assertThat(relay.refuses("call.livekit", other("https://rtc.elsewhere.example/")).message).isEqualTo("You said no")
        assertThat(asked.single().message).contains("https://rtc.elsewhere.example")
        // Nobody's call is on these, so they aren't even asked about
        for (service in listOf("https://evil.example", "https://self-made.example", "http://rtc.elsewhere.example", "https://192.168.0.1")) {
            relay.refuses("call.livekit", other(service))
        }
        assertThat(asked).hasSize(1)
        assertThat(server.called("POST", "v3/user/")).hasSize(1)
        answer = true
        relay.call("call.livekit", other("https://rtc.elsewhere.example/"))
        assertThat(server.passes.last().first).isEqualTo("https://rtc.elsewhere.example")
        assertThat(server.passes.last().third).isFalse()
    }

    @Test
    fun `tells nothing of other rooms or people`() = runTest {
        val relay = relay()
        for (id in listOf(CHAT, SECRET, "!unknown:example.org")) {
            assertThat(relay.refuses("explore.state", "{${room(id)}}").message).isEqualTo("World not found")
        }
        assertThat(server.calls).isEmpty()
        // A directory that says it's a world isn't believed
        server.answer("POST", "v3/publicRooms", """{"chunk": [{"room_id": "$CHAT", "room_type": "$WORLD_TYPE"}, {"room_id": "!b:c"}]}""")
        assertThat(relay.call("explore.list")["chunk"] as JsonArray).hasSize(1)
        server.answer("GET", "v3/rooms/$CHAT/state/m.room.create/", "{}")
        server.answer("GET", "v3/rooms/$CHAT/state/$WORLD_TYPE/", """{"secret": 1}""")
        relay.refuses("explore.state", "{${room(CHAT)}}")
        summary(CHAT, """{"room_id": "$CHAT"}""")
        assertThat(relay.refuses("explore.summary", """{"room": "$CHAT"}""").message).isEqualTo("World not found")
        server.fail("GET", "v1/room_summary/$CHAT", 403, "M_FORBIDDEN")
        assertThat(relay.refuses("explore.summary", """{"room": "$CHAT"}""").message).isEqualTo("World not found")
        relay.refuses("profile.get", """{"user_id": "@stranger:example.org"}""")
        server.answer("GET", "v3/profile/$FRIEND", """{"displayname": "F", "secret": 1}""")
        assertThat(relay.call("profile.get", """{"user_id": "$FRIEND"}""")).isEqualTo(json("""{"displayname": "F"}"""))
        relay.refuses("explore.list", """{"server": "elsewhere.example"}""")
    }

    @Test
    fun `asks every time about script permissions and another Home World`() = runTest {
        val relay = relay()
        val grants = """{"type": "$SCRIPT_GRANTS", "content": {"grants": {}}}"""
        relay.call("account.set", grants)
        relay.call("account.set", grants)
        assertThat(asked).hasSize(2)
        relay.call("account.set", """{"type": "$HOME_POINTER", "content": {${room(WORLD)}}}""")
        assertThat(asked[2].title).contains("Home World")
        assertThat(asked[2].message).contains(WORLD)
    }

    @Test
    fun `points settings only at rooms it may use`() = runTest {
        val relay = relay()
        assertThat(relay.refuses("account.set", """{"type": "$SPACE_POINTER", "content": {${room(OTHER_SPACE)}}}""").message).contains("can't be used")
        relay.refuses("account.set", """{"type": "$HOME_POINTER", "content": {${room(CHAT)}}}""")
        relay.call("account.set", """{"type": "$SPACE_POINTER", "content": {${room(SPACE)}}}""")
        relay.call("account.set", """{"type": "$HOME_POINTER", "content": {${room(WORLD)}}}""")
        assertThat(server.called("PUT", "v3/user/$ME/account_data/")).hasSize(2)
        relay.refuses("account.set", """{"type": "m.push_rules", "content": {}}""")
    }

    @Test
    fun `asks about the first upload, and needs a file`() = runTest {
        val relay = relay()
        assertThat(relay.refuses("media.upload", """{"name": "a.png"}""").message).isEqualTo("Bad file")
        val uploaded = relay.run("media.upload", json("""{"name": "a.png", "type": "image/png"}"""), RelayData(byteArrayOf(1, 2), 0))
        assertThat(uploaded.json["content_uri"].textOrNull()).isEqualTo("mxc://example.org/up")
        relay.run("media.upload", json("{}"), RelayData(byteArrayOf(1), 0))
        assertThat(asked).hasSize(1)
        assertThat(relay.run("media.download", json("""{"mxc": "mxc://a.b/c"}""")).media!!.type).isEqualTo("image/png")
        relay.refuses("media.download", """{"mxc": "https://a.b/c"}""")
    }

    @Test
    fun `asks before blocking`() = runTest {
        val relay = relay()
        relay.call("block.set", """{"user_id": "$FRIEND", "blocked": true}""")
        answer = false
        relay.refuses("block.set", """{"user_id": "$FRIEND", "blocked": false}""")
        relay.refuses("block.set", """{"user_id": "$ME", "blocked": true}""")
        assertThat(server.blocked).containsExactly(FRIEND to true)
    }

    @Test
    fun `keeps a log of what was done and what wasn't`() = runTest {
        val relay = relay()
        relay.call("world.leave", "{${room(WORLD)}}")
        relay.refuses("world.leave", "{${room(CHAT)}}")
        assertThat(record.log.map { it.action to it.ok }).containsExactly("world.leave" to true, "world.leave" to false).inOrder()
    }
}
