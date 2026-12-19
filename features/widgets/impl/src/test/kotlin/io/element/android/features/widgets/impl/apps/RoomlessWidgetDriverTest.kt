/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Haven: widget apps without a room, and the bundled bridge widgets' Create Profile window, which may only do a few things
 * in the user's rooms: read some of their state, invite its own bridge's bot, and change power levels if the user agrees.
 */
@RunWith(RobolectricTestRunner::class)
class RoomlessWidgetDriverTest {
    private val widgetId = "w"

    private class FakeProfileRooms(
        private val approves: Boolean,
        private val state: List<JSONObject> = emptyList(),
    ) : RoomlessWidgetDriver.ProfileRooms {
        override val botLocalpart = "fediverse"
        override val userId = "@me:server"
        val approvals = mutableListOf<List<String>>()
        val sent = mutableListOf<String>()

        override suspend fun approve(descriptions: List<String>): Boolean {
            approvals += descriptions
            return approves
        }

        override suspend fun readState(type: String, stateKey: String?) = state.filter { it.optString("type") == type }

        override suspend fun sendState(roomId: String, type: String, stateKey: String, content: JSONObject): String {
            sent += "$roomId $type $stateKey ${content.optString("membership")}"
            return "\$sent"
        }

        override suspend fun sendEvent(roomId: String, type: String, content: JSONObject): String {
            sent += "$roomId $type ${content.optString("body")}"
            return "\$posted"
        }

        override suspend fun redactOwn(roomId: String, eventId: String): String {
            sent += "$roomId redact $eventId"
            return "\$redacted"
        }

        override suspend fun upload(data: JSONObject) = "mxc://server/${data.optString("name")}"

        override suspend fun download(contentUri: String) = byteArrayOf(1, 2, 3)
    }

    /** The widget's side: what it's sent, and its requests. */
    private class Widget(private val driver: RoomlessWidgetDriver, private val widgetId: String, scope: TestScope) {
        private val received = Channel<JSONObject>(Channel.UNLIMITED)
        private var nextId = 0

        init {
            scope.backgroundScope.launch { driver.run() }
            scope.backgroundScope.launch { driver.incomingMessages.collect { received.send(JSONObject(it)) } }
        }

        suspend fun next(): JSONObject = received.receive()

        /** Sends a request and returns the driver's response to it. */
        suspend fun request(action: String, data: JSONObject = JSONObject()): JSONObject {
            val requestId = "r${nextId++}"
            val message = JSONObject().put("api", "fromWidget").put("widgetId", widgetId).put("requestId", requestId)
                .put("action", action).put("data", data)
            driver.send(message.toString())
            while (true) {
                val message = next()
                if (message.optString("api") == "fromWidget" && message.optString("requestId") == requestId) return message.getJSONObject("response")
            }
        }

        /** Starts the widget API, asking for [capabilities]; the ones it's given. */
        suspend fun start(capabilities: List<String>): List<String> {
            request("content_loaded")
            val ask = next()
            assertThat(ask.optString("action")).isEqualTo("capabilities")
            answer(ask, JSONObject().put("capabilities", JSONArray(capabilities)))
            val notify = next()
            assertThat(notify.optString("action")).isEqualTo("notify_capabilities")
            answer(notify, JSONObject())
            val approved = notify.getJSONObject("data").getJSONArray("approved")
            return (0 until approved.length()).map { approved.getString(it) }
        }

        private suspend fun answer(toWidget: JSONObject, response: JSONObject) {
            driver.send(JSONObject(toWidget.toString()).put("response", response).toString())
        }
    }

    private fun TestScope.widget(profileRooms: RoomlessWidgetDriver.ProfileRooms? = null, onRoomNeeded: () -> Unit = {}) = Widget(
        RoomlessWidgetDriver(
            id = widgetId,
            startOnLoad = false,
            requestOpenId = { null },
            onRoomNeeded = onRoomNeeded,
            profileRooms = profileRooms,
        ),
        widgetId,
        this,
    )

    private fun isError(response: JSONObject) = response.has("error")

    private fun member(roomId: String, userId: String, membership: String) = JSONObject()
        .put("room_id", roomId).put("type", "m.room.member").put("state_key", userId).put("content", JSONObject().put("membership", membership))

    @Test
    fun `a widget without a room is given nothing of any room's, and asking for one is passed on once`() = runTest {
        var roomNeeded = 0
        val widget = widget(onRoomNeeded = { roomNeeded++ })
        val approved = widget.start(
            listOf("org.matrix.msc2762.receive.event:m.room.message", "org.matrix.msc2762.timeline:*", "org.matrix.msc4039.download_file"),
        )
        // Only what lets it ask for a room
        assertThat(approved).containsExactly("org.matrix.msc2762.receive.event:m.room.message")

        assertThat(widget.request("org.matrix.msc2876.read_events", JSONObject().put("type", "m.room.message")).getJSONArray("events").length()).isEqualTo(0)
        assertThat(isError(widget.request("send_event", JSONObject().put("type", "m.room.message")))).isTrue()
        assertThat(isError(widget.request("send_event", JSONObject().put("type", "m.room.message").put("room_id", "!a:server")))).isTrue()
        assertThat(roomNeeded).isEqualTo(1)
    }

    @Test
    fun `a bridge widget may only invite its own bridge's bot`() = runTest {
        val profile = FakeProfileRooms(approves = false)
        val widget = widget(profile)
        val approved = widget.start(
            listOf(
                "org.matrix.msc2762.send.state_event:m.room.member#@fediverse:glowers.club",
                "org.matrix.msc2762.send.state_event:m.room.member#@eve:evil.org",
                "org.matrix.msc2762.send.state_event:m.room.member#@fediverse-evil:evil.org",
            ),
        )
        assertThat(approved).containsExactly("org.matrix.msc2762.send.state_event:m.room.member#@fediverse:glowers.club")

        val invite = widget.request("send_event", member("!a:server", "@fediverse:glowers.club", "invite"))
        assertThat(invite.optString("event_id")).isEqualTo("\$sent")
        assertThat(isError(widget.request("send_event", member("!a:server", "@eve:evil.org", "invite")))).isTrue()
        // Nothing but an invite
        assertThat(isError(widget.request("send_event", member("!a:server", "@fediverse:glowers.club", "ban")))).isTrue()
        assertThat(profile.sent).containsExactly("!a:server m.room.member @fediverse:glowers.club invite")
    }

    @Test
    fun `changing power levels is only allowed once the user agrees`() = runTest {
        val powerLevels = JSONObject().put("room_id", "!a:server").put("type", "m.room.power_levels").put("state_key", "").put("content", JSONObject())

        val declined = FakeProfileRooms(approves = false)
        val refusedWidget = widget(declined)
        assertThat(refusedWidget.start(listOf("org.matrix.msc2762.send.state_event:m.room.power_levels"))).isEmpty()
        assertThat(declined.approvals).hasSize(1)
        assertThat(isError(refusedWidget.request("send_event", powerLevels))).isTrue()
        assertThat(declined.sent).isEmpty()

        val agreed = FakeProfileRooms(approves = true)
        val allowedWidget = widget(agreed)
        assertThat(allowedWidget.start(listOf("org.matrix.msc2762.send.state_event:m.room.power_levels")))
            .containsExactly("org.matrix.msc2762.send.state_event:m.room.power_levels")
        assertThat(isError(allowedWidget.request("send_event", powerLevels))).isFalse()
        assertThat(agreed.sent).containsExactly("!a:server m.room.power_levels  ")
    }

    @Test
    fun `a bridge widget reads only the profile state of the user's rooms`() = runTest {
        fun nameEvent(roomId: String, name: String) = JSONObject().put("room_id", roomId).put("type", "m.room.name").put("state_key", "")
            .put("content", JSONObject().put("name", name))
        val name = nameEvent("!a:server", "A")
        val otherName = nameEvent("!b:server", "B")
        val widget = widget(FakeProfileRooms(approves = false, state = listOf(name, otherName)))
        val approved = widget.start(
            listOf(
                "org.matrix.msc2762.timeline:*",
                "org.matrix.msc2762.receive.state_event:m.room.name",
                "org.matrix.msc2762.receive.state_event:m.room.encryption",
            ),
        )
        assertThat(approved).containsAtLeast("org.matrix.msc2762.timeline:*", "org.matrix.msc2762.receive.state_event:m.room.name")

        val all = widget.request("org.matrix.msc2876.read_events", JSONObject().put("type", "m.room.name").put("state_key", true).put("room_ids", "*"))
        assertThat(all.getJSONArray("events").length()).isEqualTo(2)
        val one = widget.request(
            "org.matrix.msc2876.read_events",
            JSONObject().put("type", "m.room.name").put("state_key", true).put("room_ids", JSONArray().put("!b:server")),
        )
        assertThat(one.getJSONArray("events").getJSONObject(0).getString("room_id")).isEqualTo("!b:server")
        // Not a kind of state a profile room is listed with
        val encryption = widget.request(
            "org.matrix.msc2876.read_events",
            JSONObject().put("type", "m.room.encryption").put("state_key", true).put("room_ids", "*"),
        )
        assertThat(isError(encryption)).isTrue()
    }

    private val posting = listOf(
        "org.matrix.msc2762.timeline:*",
        "org.matrix.msc2762.send.event:m.room.message",
        "org.matrix.msc2762.send.event:m.room.redaction",
        "org.matrix.msc4039.upload_file",
        "org.matrix.msc2762.receive.state_event:m.space.parent",
    )

    private fun message(type: String = "m.room.message") = JSONObject().put("room_id", "!a:server").put("type", type)
        .put("content", JSONObject().put("body", "hello"))

    @Test
    fun `a bridge widget posts, deletes and uploads as the user once they agree`() = runTest {
        val profile = FakeProfileRooms(approves = true)
        val widget = widget(profile)
        assertThat(widget.start(posting)).containsExactlyElementsIn(posting)
        // Asked about all of it at once
        assertThat(profile.approvals).hasSize(1)

        assertThat(widget.request("send_event", message()).optString("event_id")).isEqualTo("\$posted")
        val redaction = JSONObject().put("room_id", "!a:server").put("type", "m.room.redaction").put("content", JSONObject().put("redacts", "\$old"))
        assertThat(widget.request("send_event", redaction).optString("event_id")).isEqualTo("\$redacted")
        assertThat(widget.request("org.matrix.msc4039.upload_file", JSONObject().put("name", "cat")).optString("content_uri")).isEqualTo("mxc://server/cat")
        // Not what it wasn't given, nor without saying where
        assertThat(isError(widget.request("send_event", message("m.reaction")))).isTrue()
        assertThat(isError(widget.request("send_event", message().apply { remove("room_id") }))).isTrue()
        assertThat(profile.sent).containsExactly("!a:server m.room.message hello", "!a:server redact \$old").inOrder()
    }

    @Test
    fun `a bridge widget posts nothing when the user doesn't agree`() = runTest {
        val profile = FakeProfileRooms(approves = false)
        val widget = widget(profile)
        assertThat(widget.start(posting)).containsExactly("org.matrix.msc2762.timeline:*")
        assertThat(isError(widget.request("send_event", message()))).isTrue()
        assertThat(isError(widget.request("org.matrix.msc4039.upload_file", JSONObject().put("name", "cat")))).isTrue()
        assertThat(profile.sent).isEmpty()
    }

    @Test
    fun `a bridge widget is never given other kinds of events to send`() = runTest {
        val profile = FakeProfileRooms(approves = true)
        val widget = widget(profile)
        val approved = widget.start(listOf("org.matrix.msc2762.timeline:*", "org.matrix.msc2762.send.event:m.call.invite"))
        assertThat(approved).containsExactly("org.matrix.msc2762.timeline:*")
        assertThat(profile.approvals).isEmpty()
        assertThat(isError(widget.request("send_event", message("m.call.invite")))).isTrue()
    }

    @Test
    fun `a bridge widget reads the user's own membership, not others'`() = runTest {
        val widget = widget(FakeProfileRooms(approves = false, state = listOf(member("!a:server", "@me:server", "join"))))
        val own = "org.matrix.msc2762.receive.state_event:m.room.member#@me:server"
        assertThat(widget.start(listOf("org.matrix.msc2762.timeline:*", own))).containsExactly("org.matrix.msc2762.timeline:*", own)
        fun read(stateKey: Any) = JSONObject().put("type", "m.room.member").put("state_key", stateKey).put("room_ids", "*")
        assertThat(widget.request("org.matrix.msc2876.read_events", read("@me:server")).getJSONArray("events").length()).isEqualTo(1)
        assertThat(isError(widget.request("org.matrix.msc2876.read_events", read("@eve:evil.org")))).isTrue()
        assertThat(isError(widget.request("org.matrix.msc2876.read_events", read(true)))).isTrue()
    }

    @Test
    fun `a bridge widget downloads only mxc files`() = runTest {
        val widget = widget(FakeProfileRooms(approves = false))
        widget.start(listOf("org.matrix.msc4039.download_file"))

        val avatar = widget.request("org.matrix.msc4039.download_file", JSONObject().put("content_uri", "mxc://server/avatar"))
        assertThat(avatar.optString("haven_file_base64")).isEqualTo("AQID")
        assertThat(isError(widget.request("org.matrix.msc4039.download_file", JSONObject().put("content_uri", "https://tracker.example/x")))).isTrue()
    }
}
