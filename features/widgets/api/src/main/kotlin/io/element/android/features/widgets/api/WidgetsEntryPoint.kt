/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import io.element.android.libraries.architecture.FeatureEntryPoint
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.RoomIdOrAlias
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.permalink.PermalinkData

/** Haven: room widgets (`im.vector.modular.widgets`), like Haven Desktop's Extensions and widget apps. */
interface WidgetsEntryPoint : FeatureEntryPoint {
    /** The room's Extensions list: open a widget, or add it to Apps. */
    fun createExtensionsNode(parentNode: Node, buildContext: BuildContext, roomId: RoomId, callback: Callback): Node

    /** A single widget, full screen. */
    fun createWidgetNode(parentNode: Node, buildContext: BuildContext, roomId: RoomId, widgetId: String, callback: Callback): Node

    /** A widget or game in the user's Apps, full screen. */
    fun createAppNode(parentNode: Node, buildContext: BuildContext, appId: String, isGame: Boolean, callback: Callback): Node

    /** A widget or game in a window of its own (see AppPopouts). */
    fun createPopoutNode(parentNode: Node, buildContext: BuildContext, target: PopoutTarget, callback: Callback, host: PopoutHost): Node

    /** Haven: a webxdc game (a .xdc file message), full screen. */
    fun createWebxdcNode(parentNode: Node, buildContext: BuildContext, roomId: RoomId, eventId: EventId, callback: Callback): Node

    interface Callback : Plugin {
        fun onDone()
        /** Opens a room (at a message of it, such as a game's, when given). */
        fun navigateToRoom(roomId: RoomId, eventId: EventId? = null)

        /** From the Extensions list: open a widget (the host pushes [createWidgetNode]). */
        fun openWidget(roomId: RoomId, widgetId: String)

        /**
         * Haven: a matrix.to (or matrix:) link from a widget, by a tap or its widget API `navigate` request (MSC2931), to
         * open in the app. By default only a room by its ID; the app's own navigator also opens aliases, users, and
         * profile/group rooms (or posts in them) in Social, like Haven Desktop. [url] is the link as the widget gave it.
         */
        fun openPermalink(link: PermalinkData, url: String) {
            if (link is PermalinkData.RoomLink) {
                (link.roomIdOrAlias as? RoomIdOrAlias.Id)?.let { navigateToRoom(it.roomId, link.eventId) }
            }
        }

        /**
         * Haven: a widget's `software.haven.create_profile` request: opens Social's Create Profile for [sessionId], see
         * [io.element.android.features.social.api.HavenCreateProfileRequests]. False when it couldn't be opened.
         */
        fun openCreateProfile(sessionId: SessionId): Boolean =
            io.element.android.features.social.api.HavenCreateProfileRequests.request(sessionId)
    }
}
