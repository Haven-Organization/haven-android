/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.startchat.impl

import androidx.compose.runtime.MutableState
import dev.zacsweers.metro.ContributesBinding
import im.vector.app.features.analytics.plan.CreatedRoom
import io.element.android.features.enterprise.api.SessionEnterpriseService
import io.element.android.features.startchat.api.ConfirmingStartDmWithMatrixUser
import io.element.android.features.startchat.api.StartDMAction
import io.element.android.libraries.architecture.AsyncAction
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.createroom.CreateRoomParameters
import io.element.android.libraries.matrix.api.createroom.RoomPreset
import io.element.android.libraries.matrix.api.roomdirectory.RoomVisibility
import io.element.android.libraries.matrix.api.room.StartDMResult
import io.element.android.libraries.matrix.api.room.history.RoomHistoryVisibility
import io.element.android.libraries.matrix.api.room.startDM
import io.element.android.libraries.matrix.api.user.MatrixUser
import io.element.android.services.analytics.api.AnalyticsService
import timber.log.Timber
import im.vector.app.features.analytics.plan.CreatedRoom.JoinRule as AnalyticsJoinRule

@ContributesBinding(SessionScope::class)
class DefaultStartDMAction(
    private val matrixClient: MatrixClient,
    private val analyticsService: AnalyticsService,
    private val sessionEnterpriseService: SessionEnterpriseService,
    private val newDmSettings: HavenNewDmSettings, // Haven
) : StartDMAction {
    override suspend fun execute(
        matrixUser: MatrixUser,
        createIfDmDoesNotExist: Boolean,
        actionState: MutableState<AsyncAction<RoomId>>,
    ) {
        actionState.value = AsyncAction.Loading
        when (val result = matrixClient.startDM(
            userId = matrixUser.userId,
            createIfDmDoesNotExist = createIfDmDoesNotExist,
            isEncryped = !sessionEnterpriseService.isEncryptionDisabledByHomeserver(),
        )) {
            is StartDMResult.Success -> {
                if (result.isNew) {
                    analyticsService.capture(CreatedRoom(isDM = true, joinRule = AnalyticsJoinRule.Invite))
                }
                actionState.value = AsyncAction.Success(result.roomId)
            }
            is StartDMResult.Failure -> {
                actionState.value = AsyncAction.Failure(result.throwable)
            }
            StartDMResult.DmDoesNotExist -> {
                val identityState = matrixClient.encryptionService.getUserIdentity(matrixUser.userId, fallbackToServer = false).getOrNull()
                // Haven: the new-DM screen, where the first message is written before the room is created
                val isSelf = matrixUser.userId == matrixClient.sessionId
                actionState.value = ConfirmingStartDmWithMatrixUser(
                    matrixUser = matrixUser,
                    isUserIdentityUnknown = identityState == null,
                    encryptionPolicy = newDmSettings.encryptionPolicy(),
                    canChooseOnlyOwner = !isSelf,
                    onlyOwner = !isSelf && newDmSettings.onlyOwner(),
                )
            }
        }
    }

    // Haven
    override suspend fun startWithFirstMessage(
        request: ConfirmingStartDmWithMatrixUser,
        message: String,
        isEncrypted: Boolean,
        onlyOwner: Boolean,
        actionState: MutableState<AsyncAction<RoomId>>,
    ) {
        val onlyMe = onlyOwner && request.canChooseOnlyOwner
        if (request.canChooseOnlyOwner) newDmSettings.setOnlyOwner(onlyOwner)
        val policy = request.encryptionPolicy
        val encrypt = policy.lockedValue(onlyMe) ?: isEncrypted
        actionState.value = AsyncAction.Loading
        // trusted_private_chat gives the invitee full control: power level 100 before room v12, an additional creator from v12.
        // private_chat gives them neither, in either kind of room, so only the creator can change the room's settings.
        // Power levels and the room version are left to the server: is_direct and the invite stay in the same call.
        val createRoomParams = CreateRoomParameters(
            name = null,
            isEncrypted = encrypt,
            isDirect = true,
            visibility = RoomVisibility.Private,
            preset = if (onlyMe) RoomPreset.PRIVATE_CHAT else RoomPreset.TRUSTED_PRIVATE_CHAT,
            historyVisibilityOverride = RoomHistoryVisibility.Invited,
            invite = listOf(request.matrixUser.userId),
        )
        matrixClient.createRoom(createRoomParams).fold(
            onSuccess = { roomId ->
                analyticsService.capture(CreatedRoom(isDM = true, joinRule = AnalyticsJoinRule.Invite))
                sendFirstMessage(roomId, message)
                actionState.value = AsyncAction.Success(roomId)
            },
            onFailure = { error ->
                Timber.w(error, "Couldn't create the DM with ${request.matrixUser.userId}")
                actionState.value = request.copy(
                    onlyOwner = onlyMe,
                    draft = message,
                    isEncrypted = encrypt,
                    sendFailed = true,
                )
            },
        )
    }

    /** The room exists from here on, so a failure only loses the message: the room is opened anyway. */
    private suspend fun sendFirstMessage(roomId: RoomId, message: String) {
        val body = message.trim()
        if (body.isEmpty()) return
        val room = matrixClient.getJoinedRoom(roomId)
        if (room == null) {
            Timber.w("The new DM $roomId isn't available to send the first message")
            return
        }
        try {
            // Like the plain composer: no HTML given, so the markdown in the body is formatted when it's sent
            room.liveTimeline.sendMessage(body = body, htmlBody = null, intentionalMentions = emptyList())
                .onFailure { Timber.w(it, "Couldn't send the first message in $roomId") }
        } finally {
            room.destroy()
        }
    }
}
