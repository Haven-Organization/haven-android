/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.startchat.api

import androidx.compose.runtime.MutableState
import io.element.android.libraries.architecture.AsyncAction
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.user.MatrixUser

/**
 * Opens a direct message with a user, reusing the existing room when there is one.
 *
 * Progress is reported into the state passed in, so the caller only has to render it.
 */
interface StartDMAction {
    /**
     * Try to find an existing DM with the given user, or create one if none exists.
     * @param matrixUser The user to start a DM with.
     * @param createIfDmDoesNotExist If true, create a DM if one does not exist. If false and the DM
     * does not exist, the action will fail with the value [ConfirmingStartDmWithMatrixUser].
     * @param actionState The state to update with the result of the action.
     */
    suspend fun execute(
        matrixUser: MatrixUser,
        createIfDmDoesNotExist: Boolean,
        actionState: MutableState<AsyncAction<RoomId>>,
    )

    /**
     * Haven: creates the DM confirmed in [request], invites the user and sends [message] as the first message.
     * On failure the state goes back to [request] with the draft kept and [ConfirmingStartDmWithMatrixUser.sendFailed] set.
     * @param isEncrypted whether to turn on end-to-end encryption.
     * @param onlyOwner true to create the room with `preset: private_chat`, so the invitee joins as a regular member;
     * false for `preset: trusted_private_chat`, which gives them full control too.
     */
    suspend fun startWithFirstMessage(
        request: ConfirmingStartDmWithMatrixUser,
        message: String,
        isEncrypted: Boolean,
        onlyOwner: Boolean,
        actionState: MutableState<AsyncAction<RoomId>>,
    )
}
