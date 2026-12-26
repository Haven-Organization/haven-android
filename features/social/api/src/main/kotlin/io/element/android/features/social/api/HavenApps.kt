/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.StateFlow

/**
 * A built-in app launched from the Apps button, matching Haven Desktop's apps framework.
 *
 * @param id stable identifier, shared with Haven Desktop (stored in the pinned apps account data).
 */
enum class HavenApp(
    val id: String,
    @StringRes val nameRes: Int,
    @DrawableRes val iconRes: Int,
) {
    Social(
        id = "social",
        nameRes = R.string.haven_app_social_name,
        iconRes = R.drawable.haven_app_social,
    );

    companion object {
        fun fromId(id: String): HavenApp? = entries.firstOrNull { it.id == id }
    }
}

/** Anything shown in the Apps picker or pinned to a bar: a built-in app, or a widget or game, bundled or added by the user. */
sealed interface HavenAppItem {
    /** Shared with Haven Desktop: it's what the app is pinned, hidden and has settings under. */
    val id: String

    data class Builtin(val app: HavenApp) : HavenAppItem {
        override val id = app.id
    }

    data class Widget(
        val app: WidgetApp,
        val name: String,
        /** The mxc:// (or, bundled, https://) avatar of the widget, if any. */
        val avatarUrl: String?,
        /** The icon saved on this device (a file path), so it shows without being loaded again. */
        val iconFile: String? = null,
    ) : HavenAppItem {
        override val id = app.id
        val roomName = app.linked?.roomName
    }

    data class Game(val app: GameApp) : HavenAppItem {
        override val id = app.id
        val name = app.name

        /** A data:image/ URL (or, bundled, an mxc:// or https:// one). */
        val icon = app.icon
        val roomName = app.origin?.roomName
    }

    /** Given to everyone by the app itself: it can be hidden, but not removed. */
    val isBundled: Boolean
        get() = when (this) {
            is Builtin -> true
            is Widget -> app.bundled
            is Game -> app.bundled
        }
}

/**
 * The room an app is about (and for a game, the message there), if any: the one a widget runs in or came from, or the one
 * a game's moves are in or it came from. Desktop's appTarget.
 */
fun HavenAppItem.targetRoom(settings: AppSettings): AppTarget? = when (this) {
    is HavenAppItem.Builtin -> null
    is HavenAppItem.Widget -> (app.roomIdWith(settings) ?: app.linked?.roomId)?.let { roomId ->
        AppTarget(roomId, null, roomName.takeIf { app.linked?.roomId == roomId })
    }
    is HavenAppItem.Game -> when (val moves = app.movesWith(settings)) {
        is GameMoves.Room -> AppTarget(moves.roomId, moves.eventId, roomName.takeIf { app.origin?.roomId == moves.roomId })
        else -> app.origin?.let { AppTarget(it.roomId, it.eventId, it.roomName) }
    }
}

data class AppTarget(val roomId: String, val eventId: String?, val roomName: String?)

/**
 * Pinned apps, widget apps and game apps, in account data shared with Haven Desktop:
 * - `software.haven.pinned_apps`: `{"pinned": [<app id>, ...]}`
 * - `software.haven.apps.widgets`, `software.haven.apps.games`, `software.haven.app_settings` (see HavenAppEntries)
 *
 * The apps bundled with Haven (see docs/haven-bundled-apps.md) come first in their lists, and aren't in the account data.
 */
interface HavenAppsService {
    /** Pinned app ids, in pin order. Unknown ids (apps Android doesn't have) are kept. */
    val pinnedAppIds: StateFlow<List<String>>

    /** Widgets: bundled ones, then those the user added, in the order they were added. */
    val widgetApps: StateFlow<List<HavenAppItem.Widget>>

    /** The bundled widget that's Haven's own copy of the page at [url], such as a bridge's widget in a room, if there is one. */
    fun bundledCopyOf(url: String): HavenAppItem.Widget?

    /** Games: bundled ones, then those the user added, in the order they were added. */
    val gameApps: StateFlow<List<HavenAppItem.Game>>

    /** The user's settings for each app, by app id. See [settingsOf]. */
    val appSettings: StateFlow<Map<String, AppSettings>>

    suspend fun setPinned(appId: String, pinned: Boolean): Result<Unit>

    /** Adds a room's widget to Apps (and pins it, like Haven Desktop). */
    suspend fun addWidgetApp(roomId: String, widgetId: String): Result<Unit>

    /** Adds a game to Apps (replacing an older entry of the same game) and pins it, like Haven Desktop. */
    suspend fun addGameApp(app: GameApp): Result<Unit>

    /** Changes what's kept for a widget or game the user added. Does nothing when it's no longer in their apps. */
    suspend fun updateWidgetApp(appId: String, change: (WidgetApp) -> WidgetApp): Result<Unit>

    suspend fun updateGameApp(appId: String, change: (GameApp) -> GameApp): Result<Unit>

    suspend fun changeSettings(appId: String, change: (AppSettings) -> AppSettings): Result<Unit>

    /** Removes a widget or game the user added, with its pin and settings. */
    suspend fun removeApp(appId: String): Result<Unit>

    /** What games keep (saves, and moves in the account). */
    val gameData: HavenGameData

    /**
     * Brings the apps up to date (in the background, at most every so often): the lists from the account data, which
     * another device may have changed, and each widget app from the copy it was added from, like Haven Desktop.
     */
    fun refresh()

    /** The user's choices about their apps (Settings > Apps), shared with Haven Desktop. */
    val appPreferences: StateFlow<HavenAppPreferences>

    /** Turns apps off altogether (or back on): the Apps button and every app, pinned ones too, are hidden. */
    suspend fun setAppsDisabled(disabled: Boolean): Result<Unit>

    /** Hides (or shows again) one app, keeping its pin and its place in the apps. */
    suspend fun setAppHidden(appId: String, hidden: Boolean): Result<Unit>
}

fun HavenAppsService.settingsOf(appId: String): AppSettings = appSettings.value[appId] ?: AppSettings()

/** What games keep in the user's account, for removing one along with it. */
interface HavenGameData {
    /** Whether the game keeps anything, in any place. */
    suspend fun hasData(app: GameApp): Boolean

    /** Deletes its saves, in every place, and its moves in the account. */
    suspend fun deleteData(app: GameApp)

    /** The game was removed: its file goes from this device's cache. */
    suspend fun forget(appId: String)
}

/**
 * Haven Desktop's `software.haven.app_preferences` account data: apps turned off altogether ([disabled]), and the ids of
 * the apps the user has hidden ([hidden]), without removing them.
 */
data class HavenAppPreferences(
    val disabled: Boolean = false,
    val hidden: List<String> = emptyList(),
) {
    /** Whether [appId] shows: apps aren't turned off, and it isn't hidden. */
    fun isShown(appId: String): Boolean = !disabled && appId !in hidden
}

/** Social's settings (Settings > Apps > Social), shared with Haven Desktop. */
interface SocialSettings {
    /** Haven Desktop's "Cross-post replies to your profile" (`Social.crossPostReplies`), on by default. */
    val crossPostReplies: StateFlow<Boolean>

    suspend fun setCrossPostReplies(enabled: Boolean): Result<Unit>

    /**
     * Haven Desktop's "Show profiles and groups as Social pages in the room list" (`Social.openRoomsAsSocial`), off by
     * default: a joined profile or group opened from the room list shows its Social page instead of its timeline.
     */
    val openRoomsAsSocial: StateFlow<Boolean>

    suspend fun setOpenRoomsAsSocial(enabled: Boolean): Result<Unit>
}
