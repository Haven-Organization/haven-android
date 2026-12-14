/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.rolesandpermissions.impl.permissions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.di.RoomScope

@ContributesNode(RoomScope::class)
@AssistedInject
class ChangeRoomPermissionsNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val presenter: ChangeRoomPermissionsPresenter,
    private val room: io.element.android.libraries.matrix.api.room.JoinedRoom,
    private val socialChatService: io.element.android.features.social.api.SocialChatService,
) : Node(buildContext, plugins = plugins) {
    interface Callback : Plugin {
        fun onComplete(changesSaved: Boolean)
    }

    private val callback: Callback = callback()

    @Composable
    override fun View(modifier: Modifier) {
        val state = presenter.present()
        // Haven: who can post in a profile or group
        val canChangePosting by androidx.compose.runtime.produceState(false, room) {
            room.roomInfoFlow.collect {
                value = room.roomPermissions().getOrNull()
                    ?.use { permissions ->
                        permissions.canUserSendState(room.sessionId, io.element.android.libraries.matrix.api.room.StateEventType.RoomPowerLevels)
                    } == true
            }
        }
        ChangeRoomPermissionsView(
            modifier = modifier,
            state = state,
            onComplete = callback::onComplete,
            havenSocialPostRow = {
                io.element.android.features.social.api.SocialPostPermissionRow(
                    roomId = room.roomId,
                    service = socialChatService,
                    canChange = canChangePosting,
                )
            },
        )
    }
}
