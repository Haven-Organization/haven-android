/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.startchat.api

import io.element.android.libraries.architecture.AsyncAction
import io.element.android.libraries.matrix.api.room.NewDmEncryptionPolicy
import io.element.android.libraries.matrix.api.user.MatrixUser

/**
 * No DM with [matrixUser] exists yet: Haven shows the new-DM screen, where the first message is written before anything is created.
 *
 * @param encryptionPolicy what the homeserver says about encrypting the new room.
 * @param canChooseOnlyOwner whether the "Make me the only owner" toggle is shown.
 * @param onlyOwner the toggle's starting value: the last choice made on this device.
 * @param draft the message being written, kept when sending failed.
 * @param isEncrypted the encryption choice made before sending failed, or null to start from the policy.
 * @param sendFailed whether the last attempt to create the room failed.
 */
data class ConfirmingStartDmWithMatrixUser(
    val matrixUser: MatrixUser,
    val isUserIdentityUnknown: Boolean,
    val encryptionPolicy: NewDmEncryptionPolicy = NewDmEncryptionPolicy(),
    val canChooseOnlyOwner: Boolean = false,
    val onlyOwner: Boolean = false,
    val draft: String = "",
    val isEncrypted: Boolean? = null,
    val sendFailed: Boolean = false,
) : AsyncAction.Confirming
