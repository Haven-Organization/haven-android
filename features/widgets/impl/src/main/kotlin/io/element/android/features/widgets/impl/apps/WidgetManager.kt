/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.AppChoice
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.WidgetRoom
import io.element.android.features.social.api.roomIdWith
import io.element.android.features.social.api.settingsOf
import io.element.android.features.social.api.widgetNeedsRoom
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.social.api.widgetTemplate
import io.element.android.features.widgets.impl.R
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.security.SecureRandom

/** Whether a widget app can be shown, and why not when it can't (Desktop's widgetAppStatus). */
sealed interface WidgetAppStatus {
    /** It runs in this room, or (null) without one. */
    data class Available(val roomId: String?) : WidgetAppStatus

    /** It's of a kind that only works in a room, and none is chosen. */
    data object NeedsRoom : WidgetAppStatus

    /** Its room doesn't have it any more. [removedBy] is whoever removed it, when the room says. */
    data class Removed(val room: HavenRoom, val removedBy: String?, val canAddBack: Boolean) : WidgetAppStatus

    data class Upgraded(val room: HavenRoom, val newRoomId: String) : WidgetAppStatus

    data class Left(val roomName: String?) : WidgetAppStatus
}

/** What the copy a widget app was added from is now, when the user has to be asked about it. */
class WidgetUpdate(val eventId: String, val content: JSONObject, val sender: String, val roomName: String) {
    val site: String? get() = widgetOrigin(content.optString("url"))
}

/**
 * Haven: the rooms widget apps run in, like Haven Desktop's manageWidget.tsx, widgetApps.ts and widgetUpdates.ts. A room
 * is one that has the widget, or one where the user may add it, which puts a copy there for everyone in it.
 */
@SingleIn(SessionScope::class)
@Inject
class WidgetManager(
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    private val appsService: HavenAppsService,
    private val rooms: HavenRooms,
    private val http: HavenHttp,
) {
    private fun text(@StringRes id: Int, vararg args: Any) = context.getString(id, *args)

    fun roomIdOf(app: WidgetApp): String? = app.roomIdWith(appsService.settingsOf(app.id))

    private fun nameOf(app: WidgetApp): String =
        appsService.widgetApps.value.firstOrNull { it.id == app.id }?.name ?: text(R.string.widgets_widget)

    /** The room's copy of the widget, if it has one. */
    fun findIn(room: HavenRoom, app: WidgetApp): JSONObject? = room.widgets.firstOrNull { event ->
        val url = event.optJSONObject("content")?.optString("url").orEmpty()
        url.isNotEmpty() && (widgetTemplate(url) == app.url || isLinked(room.roomId, event, app))
    }

    private fun isLinked(roomId: String, event: JSONObject, app: WidgetApp) =
        app.linked?.roomId == roomId && app.linked?.widgetId == event.optString("state_key")

    /** The state types adding the widget to a room writes: the ones its copy had, always including Element's. */
    private fun typesToAdd(app: WidgetApp): List<String> =
        (listOf(HavenRooms.WIDGET_EVENT_TYPE) + (app.stateTypes ?: listOf(HavenRooms.WIDGET_EVENT_TYPE, "m.widget"))).distinct()

    private fun canAdd(room: HavenRoom, app: WidgetApp) = typesToAdd(app).all { room.maySendState(rooms.me, it) }

    suspend fun status(app: WidgetApp): WidgetAppStatus {
        val roomId = roomIdOf(app) ?: return if (widgetNeedsRoom(app.type)) WidgetAppStatus.NeedsRoom else WidgetAppStatus.Available(null)
        val all = try {
            rooms.list(fresh = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not known, such as without a connection: as it was
            Timber.w(e, "Couldn't read the widget's room")
            return WidgetAppStatus.Available(roomId)
        }
        val room = all.firstOrNull { it.roomId == roomId } ?: return WidgetAppStatus.Left(app.linked?.takeIf { it.roomId == roomId }?.roomName)
        if (findIn(room, app) != null) return WidgetAppStatus.Available(roomId)
        // A site in the app works only here, so isn't for adding to the room: it runs in it as it is
        if (app.assetRoot != null) return WidgetAppStatus.Available(roomId)
        val tombstone = runCatching { http.call("GET", "/_matrix/client/v3/rooms/${Uri.encode(roomId)}/state/m.room.tombstone/") }.getOrNull()
        (tombstone?.opt("replacement_room") as? String)?.takeIf { it.isNotEmpty() }?.let { return WidgetAppStatus.Upgraded(room, it) }
        val removal = room.widgets.firstOrNull { isLinked(roomId, it, app) }
        return WidgetAppStatus.Removed(room, removal?.optString("sender")?.takeIf { it.isNotEmpty() }, canAdd(room, app))
    }

    /** The rooms listed in the menu itself: those that have the widget, the one it's in first. */
    suspend fun listedRooms(app: WidgetApp): List<HavenRoom> {
        val current = roomIdOf(app)
        val all = rooms.list().filter { !it.isSpace }
        val others = all.filter { it.roomId != current && findIn(it, app) != null }.take(MAX_LISTED)
        return listOfNotNull(all.firstOrNull { it.roomId == current }) + others
    }

    suspend fun describeRoom(app: WidgetApp): String {
        val roomId = roomIdOf(app) ?: return text(R.string.widgets_no_room)
        return runCatching { rooms.get(roomId)?.room?.name ?: text(R.string.games_room_not_in) }
            .getOrElse { app.linked?.takeIf { it.roomId == roomId }?.roomName ?: text(R.string.games_a_room) }
    }

    /** A room's name, for a place an app runs in. */
    suspend fun roomName(roomId: String): String =
        runCatching { rooms.get(roomId)?.room?.name }.getOrNull() ?: text(R.string.games_room_not_in)

    /** Sets the room a widget app runs in, or (null) none. */
    suspend fun setRoom(app: WidgetApp, roomId: String?, prompts: HavenAppPrompts) {
        appsService.changeSettings(app.id) { it.copy(room = roomId?.let { id -> WidgetRoom.Chosen(id) } ?: WidgetRoom.NoRoom) }.onFailure {
            Timber.e(it, "Couldn't set a widget's room")
            prompts.error(text(R.string.widgets_room_failed), text(R.string.games_check_connection))
        }
    }

    /** Asks whether to add the widget to a room that doesn't have it, and adds it. Whether it did. */
    suspend fun confirmAdd(app: WidgetApp, room: HavenRoom, prompts: HavenAppPrompts): Boolean {
        // A site in the app runs in the room without being added (see status)
        if (app.assetRoot != null) return true
        val name = nameOf(app)
        prompts.choose(
            text(R.string.widgets_add_to_room_title, name, room.room.name),
            text(R.string.widgets_add_to_room_text, name, room.room.name),
            listOf(AppChoice(true, text(R.string.widgets_add_it), primary = true)),
        ) ?: return false
        return try {
            addTo(room.roomId, app)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Couldn't add a widget to a room")
            prompts.error(text(R.string.widgets_add_to_room_failed), text(R.string.widgets_add_to_room_failed_text))
            false
        }
    }

    /** Puts a copy of the widget in a room: under the id its copy there had, if it was that room's. */
    private suspend fun addTo(roomId: String, app: WidgetApp) {
        val widgetId = app.linked?.takeIf { it.roomId == roomId }?.widgetId
            ?: ("haven_" + ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) })
        // With its id in the URL, for clients that don't put it there
        val url = app.url
        val hash = url.indexOf('#').let { if (it >= 0) url.substring(it) else "" }
        val base = url.removeSuffix(hash)
        val content = app.content.put("url", base + (if ('?' in base) "&" else "?") + "widgetId=" + Uri.encode(widgetId) + hash)
        val room = matrixClient.getRoom(RoomId(roomId)) ?: error("The room isn't known")
        room.use { typesToAdd(app).forEach { type -> it.sendRawState(type, widgetId, content.toString()).getOrThrow() } }
        rooms.list(fresh = true)
    }

    /** Has the user pick the room a widget app runs in, adding the widget there if need be. */
    suspend fun chooseRoom(app: WidgetApp, prompts: HavenAppPrompts, needed: Boolean = false) {
        val name = nameOf(app)
        val candidates = try {
            rooms.list().filter { !it.isSpace && (findIn(it, app) != null || canAdd(it, app)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Couldn't list the rooms for a widget")
            prompts.error(text(R.string.widgets_room_failed), text(R.string.games_check_connection))
            return
        }
        val picked = prompts.pickRoom(
            text(R.string.widgets_choose_room_title, name),
            if (needed) text(R.string.widgets_choose_room_needed, name) else text(R.string.widgets_choose_room_text),
            candidates.map { it.room },
        ) ?: return
        val room = candidates.first { it.roomId == picked.roomId }
        if (findIn(room, app) == null && !confirmAdd(app, room, prompts)) return
        setRoom(app, room.roomId, prompts)
    }

    /** A change to the copy it was added from that the user's adding it doesn't cover, nor have they ignored it. */
    suspend fun updateToAsk(app: WidgetApp): WidgetUpdate? {
        val linked = app.linked ?: return null
        val room = runCatching { rooms.get(linked.roomId) }.getOrNull() ?: return null
        val event = room.widgets.firstOrNull { it.optString("state_key") == linked.widgetId } ?: return null
        val url = (event.optJSONObject("content")?.opt("url") as? String)?.takeIf { it.isNotEmpty() } ?: return null
        val content = JSONObject(event.getJSONObject("content").toString()).put("url", widgetTemplate(url))
        if (jsonEquals(content, app.content)) return null
        val sender = event.optString("sender")
        val origin = widgetOrigin(app.url)
        val trusted = origin != null && widgetOrigin(url) == origin && (sender == app.sender || sender == rooms.me)
        val eventId = event.optString("event_id")
        if (trusted || appsService.settingsOf(app.id).ignoredUpdate == eventId) return null
        return WidgetUpdate(eventId, content, sender, room.room.name)
    }

    suspend fun accept(app: WidgetApp, update: WidgetUpdate) {
        appsService.updateWidgetApp(app.id) { it.copy(contentJson = update.content.toString(), sender = update.sender) }
            .onFailure { Timber.w(it, "Couldn't update a widget app") }
    }

    suspend fun ignore(app: WidgetApp, update: WidgetUpdate) {
        appsService.changeSettings(app.id) { it.copy(ignoredUpdate = update.eventId) }.onFailure { Timber.w(it, "Couldn't ignore a widget's update") }
    }

    /** The room "Go to room" opens: the one it runs in, or the one it came from, when the user is in it. */
    suspend fun roomToGoTo(app: WidgetApp): HavenRoom? =
        (roomIdOf(app) ?: app.linked?.roomId)?.let { runCatching { rooms.get(it) }.getOrNull() }

    fun find(appId: String): HavenAppItem.Widget? = appsService.widgetApps.value.firstOrNull { it.id == appId }

    private fun jsonEquals(a: Any?, b: Any?): Boolean = when {
        a is JSONObject && b is JSONObject -> a.length() == b.length() && a.keys().asSequence().all { b.has(it) && jsonEquals(a.opt(it), b.opt(it)) }
        a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { jsonEquals(a.opt(it), b.opt(it)) }
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }

    private companion object {
        const val MAX_LISTED = 8
    }
}
