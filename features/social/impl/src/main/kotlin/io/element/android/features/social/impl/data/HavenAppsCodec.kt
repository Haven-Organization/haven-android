/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import io.element.android.features.social.api.AppSettings
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameMoves
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.WidgetRoom
import io.element.android.features.social.api.widgetTemplate
import org.json.JSONArray
import org.json.JSONObject

/*
 * Haven: widget and game apps in the account data shared with Haven Desktop:
 * - `software.haven.apps.games`: `{"games": [...]}`
 * - `software.haven.apps.widgets`: `{"widgets": [...]}`
 * - `software.haven.app_settings`: `{"apps": {"<app id>": {...}}}`
 *
 * Until a list is first changed, it's made from the links kept before it (`software.haven.game_apps`,
 * `software.haven.widget_apps`), which are left as they are. Fields this version doesn't know are kept.
 */
internal object HavenAppsCodec {
    const val LEGACY_WIDGET_TYPE = "im.vector.modular.widgets"
    const val WIDGET_TYPE = "m.widget"
    private val WIDGET_STATE_TYPES = listOf(LEGACY_WIDGET_TYPE, WIDGET_TYPE)

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

    private fun JSONArray.values(): List<Any?> = (0 until length()).map { opt(it) }

    /** Sets a field, or removes it when there's no value. */
    private fun JSONObject.field(key: String, value: Any?) = apply { if (value == null) remove(key) else put(key, value) }

    // Games

    /** The stored games: as they are, or made from the old links when there's no list yet. */
    fun storedGames(content: JSONObject?, old: JSONObject?): List<Any?> {
        content?.optJSONArray("games")?.let { return it.values() }
        return old?.optJSONArray("games")?.values().orEmpty().mapNotNull { (it as? JSONObject)?.let(::migratedGame) }
    }

    private fun migratedGame(link: JSONObject): JSONObject? {
        val roomId = link.opt("room_id") as? String ?: return null
        val eventId = link.opt("event_id") as? String ?: return null
        return JSONObject()
            .put("id", "game:$roomId/$eventId")
            .field("name", link.opt("name"))
            .put("source", JSONObject().put("room_id", roomId).put("event_id", eventId))
            .field("icon", link.opt("icon"))
            .field("flash", link.opt("flash"))
            .put("origin", JSONObject().put("room_id", roomId).put("event_id", eventId).field("room_name", link.opt("room_name")))
            .put("moves_with_origin", true)
    }

    fun game(value: Any?): GameApp? {
        val e = value as? JSONObject ?: return null
        val originJson = e.optJSONObject("origin")
        val originRoom = originJson?.text("room_id")
        val originEvent = originJson?.text("event_id")
        return GameApp(
            id = e.text("id") ?: return null,
            name = e.text("name") ?: return null,
            source = gameSource(e.optJSONObject("source")) ?: return null,
            saveKey = e.text("save_key"),
            icon = e.text("icon")?.takeIf { it.startsWith("data:image/") },
            flash = e.opt("flash") == true,
            fileName = e.text("filename"),
            mimeType = e.text("mimetype"),
            size = (e.opt("size") as? Number)?.toLong(),
            origin = if (originRoom != null && originEvent != null) GameApp.Origin(originRoom, originEvent, originJson.text("room_name")) else null,
            usesMoves = e.opt("uses_moves") as? Boolean,
            movesWithOrigin = e.opt("moves_with_origin") == true,
        )
    }

    private fun gameSource(json: JSONObject?): GameSource? {
        json ?: return null
        json.text("mxc")?.takeIf { it.startsWith("mxc://") }?.let { return GameSource.Mxc(it) }
        val roomId = json.opt("room_id") as? String ?: return null
        val eventId = json.opt("event_id") as? String ?: return null
        return GameSource.Event(roomId, eventId)
    }

    /** [app] as it's stored, over [before]'s fields (its entry now, if any), keeping those not known here. */
    fun storeGame(app: GameApp, before: JSONObject? = null): JSONObject {
        val source = when (val s = app.source) {
            is GameSource.Mxc -> JSONObject().put("mxc", s.url)
            is GameSource.Event -> JSONObject().put("room_id", s.roomId).put("event_id", s.eventId)
            is GameSource.Web -> error("Only bundled games are on the web")
        }
        return (before?.let { JSONObject(it.toString()) } ?: JSONObject())
            .put("id", app.id)
            .put("name", app.name)
            .put("source", source)
            .field("save_key", app.saveKey)
            .field("icon", app.icon)
            .field("flash", true.takeIf { app.flash })
            .field("filename", app.fileName)
            .field("mimetype", app.mimeType)
            .field("size", app.size)
            .field("uses_moves", app.usesMoves)
            .field("origin", app.origin?.let { JSONObject().put("room_id", it.roomId).put("event_id", it.eventId).field("room_name", it.roomName) })
            .field("moves_with_origin", true.takeIf { app.defaultMoves is GameMoves.Room })
    }

    // Widgets

    /** The stored widgets: as they are, or made from the old links when there's no list yet. Their URLs are templates. */
    fun storedWidgets(content: JSONObject?, old: JSONObject?): List<Any?> {
        val list = content?.optJSONArray("widgets")?.values()
            ?: old?.optJSONArray("widgets")?.values().orEmpty().mapNotNull { (it as? JSONObject)?.let(::migratedWidget) }
        return list.map(::withTemplate)
    }

    private fun migratedWidget(link: JSONObject): JSONObject? {
        val roomId = link.opt("room_id") as? String ?: return null
        val widgetId = link.opt("widget_id") as? String ?: return null
        return JSONObject()
            .put("id", "widget:$roomId/$widgetId")
            .field("content", link.opt("content"))
            .field("sender", link.opt("sender"))
            .put("linked", JSONObject().put("room_id", roomId).put("widget_id", widgetId).field("room_name", link.opt("room_name")))
            .field("state_types", link.opt("state_types"))
            .put("default_room_id", roomId)
    }

    private fun withTemplate(value: Any?): Any? {
        val entry = value as? JSONObject ?: return value
        val content = widgetContent(entry.optJSONObject("content")) ?: return value
        return JSONObject(entry.toString()).put("content", content)
    }

    /** A widget's content with its URL as a template, or null when it has none (it was removed). */
    fun widgetContent(content: JSONObject?): JSONObject? {
        val url = content?.opt("url") as? String ?: return null
        return JSONObject(content.toString()).put("url", widgetTemplate(url))
    }

    fun widget(value: Any?): WidgetApp? {
        val e = value as? JSONObject ?: return null
        val linked = e.optJSONObject("linked")
        val roomId = linked?.text("room_id")
        val widgetId = linked?.text("widget_id")
        return WidgetApp(
            id = e.text("id") ?: return null,
            contentJson = widgetContent(e.optJSONObject("content"))?.toString() ?: return null,
            sender = e.text("sender"),
            linked = if (roomId != null && widgetId != null) WidgetApp.Linked(roomId, widgetId, linked.text("room_name")) else null,
            stateTypes = e.optJSONArray("state_types")?.values()?.filterIsInstance<String>()?.filter { it in WIDGET_STATE_TYPES },
            defaultRoomId = e.text("default_room_id"),
        )
    }

    fun storeWidget(app: WidgetApp, before: JSONObject? = null): JSONObject = (before?.let { JSONObject(it.toString()) } ?: JSONObject())
        .put("id", app.id)
        .put("content", JSONObject(app.contentJson))
        .field("sender", app.sender)
        .field("linked", app.linked?.let { JSONObject().put("room_id", it.roomId).put("widget_id", it.widgetId).field("room_name", it.roomName) })
        .field("state_types", app.stateTypes?.let(::JSONArray))
        .field("default_room_id", app.defaultRoomId)

    // Both lists

    fun hasId(value: Any?, id: String): Boolean = (value as? JSONObject)?.opt("id") == id

    /** A list's content with [list] as its entries, keeping its other fields. */
    fun withList(content: JSONObject?, key: String, list: List<Any?>): JSONObject =
        (content?.let { JSONObject(it.toString()) } ?: JSONObject()).put(key, JSONArray(list))

    // Settings

    private fun settingsJson(content: JSONObject?, appId: String): JSONObject? = content?.optJSONObject("apps")?.optJSONObject(appId)

    fun settings(content: JSONObject?, appId: String): AppSettings {
        val s = settingsJson(content, appId) ?: return AppSettings()
        return AppSettings(
            room = when {
                s.has("room_id") && s.isNull("room_id") -> WidgetRoom.NoRoom
                else -> s.text("room_id")?.let { WidgetRoom.Chosen(it) } ?: WidgetRoom.NotChosen
            },
            ignoredUpdate = s.text("ignored_update"),
            moves = moves(s.optJSONObject("moves")),
            saves = saves(s.optJSONObject("saves")),
            warnUnkept = s.opt("warn_unkept") as? Boolean,
            usesMoves = s.opt("uses_moves") as? Boolean,
            saveKey = s.text("save_key"),
        )
    }

    private fun moves(json: JSONObject?): GameMoves? = when (json?.opt("kind")) {
        "account" -> GameMoves.Account
        "none" -> GameMoves.None
        "room" -> {
            val roomId = json.opt("room_id") as? String
            val eventId = json.opt("event_id") as? String
            if (roomId != null && eventId != null) GameMoves.Room(roomId, eventId) else null
        }
        else -> null
    }

    private fun saves(json: JSONObject?): GameSaves? = when (json?.opt("kind")) {
        "account" -> GameSaves.Account
        "room" -> (json.opt("room_id") as? String)?.let { GameSaves.Room(it) }
        else -> null
    }

    /**
     * Every app's settings with [appId]'s changed. Only the fields that differ are written, so what this version doesn't
     * know (a kind of place added later, say) is kept.
     */
    fun withSettings(content: JSONObject?, appId: String, change: (AppSettings) -> AppSettings): JSONObject {
        val before = settings(content, appId)
        val after = change(before)
        val next = content?.let { JSONObject(it.toString()) } ?: JSONObject()
        val apps = next.optJSONObject("apps") ?: JSONObject().also { next.put("apps", it) }
        val own = apps.optJSONObject(appId) ?: JSONObject().also { apps.put(appId, it) }
        if (after.room != before.room) {
            own.field(
                "room_id",
                when (val room = after.room) {
                    WidgetRoom.NotChosen -> null
                    WidgetRoom.NoRoom -> JSONObject.NULL
                    is WidgetRoom.Chosen -> room.roomId
                },
            )
        }
        if (after.ignoredUpdate != before.ignoredUpdate) own.field("ignored_update", after.ignoredUpdate)
        if (after.moves != before.moves) {
            own.field(
                "moves",
                when (val moves = after.moves) {
                    null -> null
                    GameMoves.Account -> JSONObject().put("kind", "account")
                    GameMoves.None -> JSONObject().put("kind", "none")
                    is GameMoves.Room -> JSONObject().put("kind", "room").put("room_id", moves.roomId).put("event_id", moves.eventId)
                },
            )
        }
        if (after.saves != before.saves) {
            own.field(
                "saves",
                when (val saves = after.saves) {
                    null -> null
                    GameSaves.Account -> JSONObject().put("kind", "account")
                    is GameSaves.Room -> JSONObject().put("kind", "room").put("room_id", saves.roomId)
                },
            )
        }
        if (after.warnUnkept != before.warnUnkept) own.field("warn_unkept", after.warnUnkept)
        if (after.usesMoves != before.usesMoves) own.field("uses_moves", after.usesMoves)
        if (after.saveKey != before.saveKey) own.field("save_key", after.saveKey)
        return next
    }

    /** Every app's settings without [appId]'s, or null when it has none. */
    fun withoutSettings(content: JSONObject?, appId: String): JSONObject? {
        if (content?.optJSONObject("apps")?.has(appId) != true) return null
        return JSONObject(content.toString()).apply { getJSONObject("apps").remove(appId) }
    }
}
