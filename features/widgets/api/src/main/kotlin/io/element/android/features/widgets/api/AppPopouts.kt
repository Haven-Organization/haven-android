/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

import android.content.Context
import android.graphics.Bitmap
import android.os.Parcelable
import com.bumble.appyx.core.plugin.Plugin
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import kotlinx.parcelize.Parcelize

/** What a window of its own shows. */
sealed interface PopoutTarget : Parcelable {
    /** Tells it apart from the others: each has one window at most. */
    val key: String
    val isGame: Boolean

    /** A widget or game in the user's Apps. */
    @Parcelize
    data class App(val appId: String, override val isGame: Boolean) : PopoutTarget {
        override val key: String get() = "app/$appId"
    }

    /** A game, from its message. */
    @Parcelize
    data class GameMessage(val roomId: RoomId, val eventId: EventId) : PopoutTarget {
        override val key: String get() = "game/${roomId.value}/${eventId.value}"
        override val isGame: Boolean get() = true
    }

    /** A room's widget. */
    @Parcelize
    data class RoomWidget(val roomId: RoomId, val widgetId: String) : PopoutTarget {
        override val key: String get() = "widget/${roomId.value}/$widgetId"
        override val isGame: Boolean get() = false
    }
}

/** Haven: widgets and games in windows of their own, with their own card in the phone's app switcher. */
interface AppPopouts {
    /** Opens the window, or brings it to the front when it's open already. */
    fun open(context: Context, sessionId: SessionId, target: PopoutTarget)
}

/** The window a widget or game is in. */
interface PopoutHost : Plugin {
    /** What the window is shown as in the app switcher. */
    fun describe(name: String, icon: Bitmap)

    fun close()
}
