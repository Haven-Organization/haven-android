/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.home.api

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import io.element.android.libraries.architecture.FeatureEntryPoint
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.room.JoinedRoom

interface HomeEntryPoint : FeatureEntryPoint {
    fun createNode(
        parentNode: Node,
        buildContext: BuildContext,
        callback: Callback,
    ): Node

    interface Callback : Plugin {
        fun navigateToRoom(roomId: RoomId, eventId: EventId?, joinedRoom: JoinedRoom?)
        fun navigateToCreateRoom()
        fun navigateToCreateSpace()
        fun navigateToSettings()
        fun navigateToSetUpRecovery()
        fun navigateToEnterRecoveryKey()
        fun navigateToRoomSettings(roomId: RoomId)
        fun navigateToBugReport()
        fun navigateToAddAccount()
        fun navigateToSession(sessionId: SessionId)

        /** Haven: open an app from the Apps button or a pinned app (see HavenApp). */
        fun navigateToHavenApp(appId: String, isGame: Boolean) {}

        /** Haven: Settings → Apps, at [appId]'s settings. */
        fun navigateToHavenAppSettings(appId: String) {}

        /** Haven: an event picked from Notifications (in Social, for a profile or group room). */
        fun navigateToNotificationEvent(roomId: RoomId, eventId: EventId) = navigateToRoom(roomId, eventId, null)

        /** Haven: what a profile or group's Social page opened from the room list leaves to the app (its settings, chat…). */
        fun socialCallback(): io.element.android.features.social.api.SocialEntryPoint.Callback? = null
    }
}
