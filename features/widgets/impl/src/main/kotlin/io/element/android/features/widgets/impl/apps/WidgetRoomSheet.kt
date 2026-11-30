/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import io.element.android.features.social.api.AppPlace
import io.element.android.features.social.api.AppPlaceOption
import io.element.android.features.social.api.HavenAppPlaceSheet
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.widgetNeedsRoom
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.widgets.impl.R
import timber.log.Timber

/** Haven: the room a widget app runs in, to choose, like Haven Desktop's WidgetRoomMenu. */
@Composable
internal fun WidgetRoomSheet(
    manager: WidgetManager,
    app: WidgetApp,
    onDismiss: () -> Unit,
    onChange: (suspend (HavenAppPrompts) -> Unit) -> Unit,
) {
    val noRoom = stringResource(R.string.widgets_no_room)
    val options by produceState<List<AppPlaceOption>?>(null, app) {
        val current = manager.roomIdOf(app)
        val rooms = runCatching { manager.listedRooms(app) }.onFailure { Timber.w(it, "Couldn't list a widget's rooms") }.getOrDefault(emptyList())
        val none = AppPlaceOption("none", noRoom, AppPlace.None, active = current == null) { onChange { manager.setRoom(app, null, it) } }
        value = listOf(none).filter { !widgetNeedsRoom(app.type) } + rooms.map { room ->
            AppPlaceOption(room.roomId, room.room.name, AppPlace.Room(room.room), active = room.roomId == current) {
                onChange { manager.setRoom(app, room.roomId, it) }
            }
        }
    }
    HavenAppPlaceSheet(
        title = stringResource(R.string.widgets_room_title),
        description = stringResource(R.string.widgets_room_description) +
            (widgetOrigin(app.url)?.let { " " + stringResource(R.string.widgets_room_site, it) } ?: ""),
        options = options,
        onChooseRoom = { onChange { manager.chooseRoom(app, it) } },
        onDismiss = onDismiss,
    )
}
