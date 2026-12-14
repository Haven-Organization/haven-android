/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import io.element.android.libraries.matrix.api.core.RoomId

/**
 * Haven: the image viewer for a picture or banner (not an event's media) anywhere in a session. Element X's viewer only
 * opens within a room (it's in the room's DI graph), though such an image needs nothing from it: this opens it within
 * [preferredRoomId] when the user is in it, else any room they're in.
 */
interface RoomlessImageViewer {
    fun createNode(
        parentNode: Node,
        buildContext: BuildContext,
        name: String,
        url: String,
        preferredRoomId: RoomId? = null,
        onDone: () -> Unit,
    ): Node
}
