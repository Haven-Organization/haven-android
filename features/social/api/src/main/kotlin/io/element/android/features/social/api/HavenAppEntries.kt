/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import org.json.JSONObject

/*
 * Haven: widget and game apps as Haven Desktop keeps them (its gameApps.ts, widgetApps.ts and appSettings.ts). An app is
 * the widget or the game itself, not the room or message it was found in.
 */

/** Where a game's file is fetched from. */
sealed interface GameSource {
    /** A file anyone can fetch. */
    data class Mxc(val url: String) : GameSource

    /** The message the game was shared in: the only place with the key of an encrypted file. */
    data class Event(val roomId: String, val eventId: String) : GameSource

    /** A file on the web, or (as a relative path) in the app: only for bundled games. */
    data class Web(val url: String) : GameSource
}

/** Where a webxdc game's moves are kept. */
sealed interface GameMoves {
    /** With the game's message in a room, for everyone there: the only place with other players. */
    data class Room(val roomId: String, val eventId: String) : GameMoves

    /** In the player's account data. */
    data object Account : GameMoves

    /** Nowhere: the game has them until it's closed. */
    data object None : GameMoves
}

/** Where a game's save is kept. Both are the player's alone. */
sealed interface GameSaves {
    data object Account : GameSaves

    /** In the player's own account data for a room. */
    data class Room(val roomId: String) : GameSaves
}

data class GameApp(
    val id: String,
    val name: String,
    val source: GameSource,
    /** A hash of the game's file, which says what game it is. Not known yet for a game from an old link. */
    val saveKey: String? = null,
    /** A small copy of the game's own icon, as a data:image/ URL (or the host's, for a bundled game). */
    val icon: String? = null,
    val flash: Boolean = false,
    /** The file's name and type, for the message when the user shares the game in a room. */
    val fileName: String? = null,
    val mimeType: String? = null,
    val size: Long? = null,
    /** The message the game was added from. */
    val origin: Origin? = null,
    val bundled: Boolean = false,
    /** Whether the game keeps moves at all, as far as its files say. Null until it's been opened. */
    val usesMoves: Boolean? = null,
    /** A game from an old link was played in its message's room, and still is unless the user chose. */
    val movesWithOrigin: Boolean = false,
) {
    data class Origin(val roomId: String, val eventId: String, val roomName: String?)

    /** Where its moves are when the user hasn't chosen. */
    val defaultMoves: GameMoves
        get() = origin?.takeIf { movesWithOrigin }?.let { GameMoves.Room(it.roomId, it.eventId) } ?: GameMoves.Account
}

data class WidgetApp(
    val id: String,
    /** The widget, as a room's state would have it, with its URL as a template, as JSON. */
    val contentJson: String,
    /** Who set the copy it was added from, when last followed. */
    val sender: String? = null,
    /** The copy it was added from, which is followed for changes. */
    val linked: Linked? = null,
    /** The state event types the copy was set under, which adding the widget to a room writes too. */
    val stateTypes: List<String>? = null,
    /** The room it runs in when the user hasn't chosen. */
    val defaultRoomId: String? = null,
    val bundled: Boolean = false,
    /** Bundled ones only: its site may use shared memory (SharedArrayBuffer), see docs/haven-bundled-apps.md. */
    val sharedMemory: Boolean = false,
    /** Bundled ones only: its site may ask for the microphone. */
    val microphone: Boolean = false,
    /** Bundled ones only: it may act as the user in 3D worlds, with their consent. */
    val worldRelay: Boolean = false,
    /**
     * Bundled ones only, for a site that's in the app: its folder in the app's assets (such as `haven_apps/bridges/nostr`),
     * served at the https origin of its [url] alone (see [bundledSiteHost]).
     */
    val assetRoot: String? = null,
    /**
     * For a bundled bridge widget: the addresses of the pages it's a copy of, which the bridges put in rooms. Haven opens
     * this one instead of them (see [isCopyOf]).
     */
    val copyOf: List<String> = emptyList(),
) {
    data class Linked(val roomId: String, val widgetId: String, val roomName: String?)

    val content: JSONObject get() = JSONObject(contentJson)

    /** Its URL, as a template. */
    val url: String get() = content.optString("url")

    val type: String? get() = (content.opt("type") as? String)?.takeIf { it.isNotEmpty() }

    /** Whether it's Haven's own copy of the page at [url]. */
    fun isCopyOf(url: String): Boolean = copyOf.isNotEmpty() && widgetPage(url)?.let { page -> copyOf.any { widgetPage(it) == page } } == true
}

/** The user's choices about one widget or game app (`software.haven.app_settings`). */
data class AppSettings(
    /** A widget: the room it runs in. */
    val room: WidgetRoom = WidgetRoom.NotChosen,
    /** A widget: the event of a change to it that the user chose not to take. */
    val ignoredUpdate: String? = null,
    val moves: GameMoves? = null,
    val saves: GameSaves? = null,
    /** Whether to say when a game makes a move that's kept nowhere: yes, unless false. */
    val warnUnkept: Boolean? = null,
    /** A bundled game's, once it's been opened. */
    val usesMoves: Boolean? = null,
    val saveKey: String? = null,
)

sealed interface WidgetRoom {
    data object NotChosen : WidgetRoom

    data object NoRoom : WidgetRoom

    data class Chosen(val roomId: String) : WidgetRoom
}

/** Where a game keeps its moves (Desktop's gameMoves). */
fun GameApp.movesWith(settings: AppSettings): GameMoves = when {
    // Flash games have no moves.
    flash -> GameMoves.None
    settings.moves != null -> settings.moves
    (usesMoves ?: settings.usesMoves) == false -> GameMoves.None
    else -> defaultMoves
}

/** Where a game keeps its save (Desktop's gameSaves). */
fun savesWith(settings: AppSettings): GameSaves = settings.saves ?: GameSaves.Account

/** What a game's save and moves are kept under, when it's known. */
fun GameApp.saveKeyWith(settings: AppSettings): String? = saveKey ?: settings.saveKey

/** The room a widget app runs in, or null when it runs without one (Desktop's widgetAppRoomId). */
fun WidgetApp.roomIdWith(settings: AppSettings): String? = when (val room = settings.room) {
    WidgetRoom.NotChosen -> defaultRoomId
    WidgetRoom.NoRoom -> null
    is WidgetRoom.Chosen -> room.roomId
}

/** The user's app for a game in a message, if there is one (Desktop's findGameAppFor). */
fun List<GameApp>.findFor(roomId: String, eventId: String, mxc: String?, saveKey: String?): GameApp? = firstOrNull { app ->
    val source = app.source
    saveKey != null && app.saveKey == saveKey ||
        mxc != null && source is GameSource.Mxc && source.url == mxc ||
        source is GameSource.Event && source.roomId == roomId && source.eventId == eventId ||
        app.origin?.roomId == roomId && app.origin.eventId == eventId
}

/** What a game's save is known by on this device: a room's is told apart by its room (Desktop's webxdcSaveSlot). */
fun gameSaveSlot(saveKey: String, saves: GameSaves): String = when (saves) {
    GameSaves.Account -> saveKey
    is GameSaves.Room -> "$saveKey@${saves.roomId}"
}

/** The app for a room's widget, if there is one (Desktop's findWidgetAppFor). */
fun List<HavenAppItem.Widget>.findFor(roomId: String, widgetId: String, url: String): HavenAppItem.Widget? {
    val template = widgetTemplate(url)
    return firstOrNull { it.app.url == template || it.app.linked?.roomId == roomId && it.app.linked.widgetId == widgetId }
        ?: firstOrNull { it.app.isCopyOf(url) }
}

/**
 * Haven: the host a bundled widget's site in the app is served at, one for each, so each has its own origin and storage.
 * Never looked up: the widget's web view serves it from the app.
 *
 * Each Matrix account on the device has its own [slot], so its storage is apart from the others'.
 */
fun bundledSiteHost(id: String, slot: Int = 0) = id + (if (slot == 0) "" else ".a$slot") + ".bundled.haven-android.invalid"
