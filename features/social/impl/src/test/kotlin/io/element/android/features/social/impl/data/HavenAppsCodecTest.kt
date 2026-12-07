/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.api.AppSettings
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameMoves
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.WidgetRoom
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: the widget and game apps in the account data shared with Haven Desktop. */
@RunWith(RobolectricTestRunner::class)
class HavenAppsCodecTest {
    private val roomId = "!SWFwvHGCwXkwOKoYJq:glowers.club"
    private val eventId = "\$UE4FsPG7GdoEPrepNXjukPuK33BJ_Yq1OYt7f7UI3Jg"

    @Test
    fun `games from the old links get Haven Desktop's ids, so their pins still match`() {
        val old = JSONObject().put(
            "games",
            JSONArray().put(JSONObject().put("room_id", roomId).put("event_id", eventId).put("name", "Toss the Turtle").put("room_name", "Games")),
        )
        val game = HavenAppsCodec.storedGames(content = null, old = old).mapNotNull(HavenAppsCodec::game).single()

        assertThat(game.id).isEqualTo("game:$roomId/$eventId")
        assertThat(game.name).isEqualTo("Toss the Turtle")
        assertThat(game.source).isEqualTo(GameSource.Event(roomId, eventId))
        assertThat(game.origin).isEqualTo(GameApp.Origin(roomId, eventId, "Games"))
        // A game from a room keeps its moves with that room, as it did before
        assertThat(game.defaultMoves).isEqualTo(GameMoves.Room(roomId, eventId))
    }

    @Test
    fun `widgets from the old links get Haven Desktop's ids and open in their room`() {
        val old = JSONObject().put(
            "widgets",
            JSONArray().put(
                JSONObject().put("room_id", roomId).put("widget_id", "w1").put("content", JSONObject().put("url", "https://example.org/?widgetId=w1&a=1")),
            ),
        )
        val widget = HavenAppsCodec.storedWidgets(content = null, old = old).mapNotNull(HavenAppsCodec::widget).single()

        assertThat(widget.id).isEqualTo("widget:$roomId/w1")
        assertThat(widget.linked).isEqualTo(WidgetApp.Linked(roomId, "w1", null))
        assertThat(widget.defaultRoomId).isEqualTo(roomId)
        // Its URL is kept as a template, without the widget id the room's copy had
        assertThat(JSONObject(widget.contentJson).getString("url")).isEqualTo("https://example.org/?a=1")
    }

    @Test
    fun `the new lists are taken over the old links`() {
        val content = JSONObject().put("games", JSONArray())
        val old = JSONObject().put("games", JSONArray().put(JSONObject().put("room_id", roomId).put("event_id", eventId)))
        assertThat(HavenAppsCodec.storedGames(content, old)).isEmpty()
    }

    @Test
    fun `a game is stored and read back unchanged`() {
        val game = GameApp(
            id = "game:$roomId/$eventId",
            name = "Toss the Turtle",
            source = GameSource.Mxc("mxc://glowers.club/turtle"),
            saveKey = "abc",
            icon = "data:image/png;base64,AAAA",
            flash = true,
            fileName = "turtle.swf",
            mimeType = "application/x-shockwave-flash",
            size = 1234,
            origin = GameApp.Origin(roomId, eventId, "Games"),
            usesMoves = true,
            movesWithOrigin = true,
        )
        assertThat(HavenAppsCodec.game(HavenAppsCodec.storeGame(game))).isEqualTo(game)
    }

    @Test
    fun `a widget is stored and read back unchanged`() {
        val widget = WidgetApp(
            id = "widget:abc",
            contentJson = JSONObject().put("type", "m.custom").put("url", "https://example.org/?a=1").put("name", "W").toString(),
            sender = "@alice:glowers.club",
            linked = WidgetApp.Linked(roomId, "w1", "Room"),
            stateTypes = listOf(HavenAppsCodec.WIDGET_TYPE),
            defaultRoomId = roomId,
        )
        val read = HavenAppsCodec.widget(HavenAppsCodec.storeWidget(widget))!!
        assertThat(read.copy(contentJson = "")).isEqualTo(widget.copy(contentJson = ""))
        assertThat(JSONObject(read.contentJson).toString()).isEqualTo(JSONObject(widget.contentJson).toString())
    }

    @Test
    fun `fields Haven Desktop wrote that this version doesn't know are kept`() {
        val before = JSONObject().put("id", "game:x").put("desktop_only", "kept")
        val game = GameApp(id = "game:x", name = "X", source = GameSource.Mxc("mxc://a/b"))
        assertThat(HavenAppsCodec.storeGame(game, before).getString("desktop_only")).isEqualTo("kept")

        val list = HavenAppsCodec.withList(JSONObject().put("version", 2), "games", listOf(before))
        assertThat(list.getInt("version")).isEqualTo(2)
        assertThat(list.getJSONArray("games").length()).isEqualTo(1)

        val settings = JSONObject().put("apps", JSONObject().put("game:x", JSONObject().put("future", true)))
        val changed = HavenAppsCodec.withSettings(settings, "game:x") { it.copy(saves = GameSaves.Account) }
        assertThat(changed.getJSONObject("apps").getJSONObject("game:x").getBoolean("future")).isTrue()
    }

    @Test
    fun `a web game can't be stored, only bundled games are on the web`() {
        val game = GameApp(id = "bundled:x", name = "X", source = GameSource.Web("games/x.xdc"), bundled = true)
        val failure = runCatching { HavenAppsCodec.storeGame(game) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `only image data URLs are taken as a game's icon, and only known widget state types`() {
        val game = HavenAppsCodec.game(
            JSONObject().put("id", "game:x").put("name", "X").put("source", JSONObject().put("mxc", "mxc://a/b")).put("icon", "https://tracker.example/x.png"),
        )!!
        assertThat(game.icon).isNull()

        val widget = HavenAppsCodec.widget(
            JSONObject().put("id", "widget:x").put("content", JSONObject().put("url", "https://example.org/"))
                .put("state_types", JSONArray().put("m.widget").put("m.room.power_levels")),
        )!!
        assertThat(widget.stateTypes).containsExactly("m.widget")
    }

    @Test
    fun `settings are read and written like Haven Desktop's`() {
        val content = HavenAppsCodec.withSettings(null, "widget:x") {
            it.copy(room = WidgetRoom.NoRoom, moves = GameMoves.Room(roomId, eventId), saves = GameSaves.Room(roomId))
        }
        val own = content.getJSONObject("apps").getJSONObject("widget:x")
        // No room is an explicit null, not a missing field (which means "not chosen yet")
        assertThat(own.has("room_id") && own.isNull("room_id")).isTrue()
        assertThat(own.getJSONObject("moves").getString("kind")).isEqualTo("room")
        assertThat(own.getJSONObject("saves").getString("kind")).isEqualTo("room")

        assertThat(HavenAppsCodec.settings(content, "widget:x")).isEqualTo(
            AppSettings(
                room = WidgetRoom.NoRoom,
                moves = GameMoves.Room(roomId, eventId),
                saves = GameSaves.Room(roomId),
            )
        )
        assertThat(HavenAppsCodec.withoutSettings(content, "widget:x")!!.getJSONObject("apps").has("widget:x")).isFalse()
        assertThat(HavenAppsCodec.withoutSettings(content, "widget:other")).isNull()
    }
}
