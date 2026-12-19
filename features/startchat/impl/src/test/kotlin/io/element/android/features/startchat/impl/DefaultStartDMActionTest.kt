/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.startchat.impl

import androidx.compose.runtime.mutableStateOf
import com.google.common.truth.Truth.assertThat
import im.vector.app.features.analytics.plan.CreatedRoom
import io.element.android.features.enterprise.api.SessionEnterpriseService
import io.element.android.features.enterprise.test.FakeSessionEnterpriseService
import io.element.android.features.startchat.api.ConfirmingStartDmWithMatrixUser
import io.element.android.libraries.architecture.AsyncAction
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.createroom.CreateRoomParameters
import io.element.android.libraries.matrix.api.createroom.RoomPreset
import io.element.android.libraries.matrix.api.encryption.identity.IdentityState
import io.element.android.libraries.matrix.api.room.NewDmEncryptionPolicy
import io.element.android.libraries.matrix.test.AN_EXCEPTION
import io.element.android.libraries.matrix.test.A_ROOM_ID
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.encryption.FakeEncryptionService
import io.element.android.libraries.matrix.test.room.FakeJoinedRoom
import io.element.android.libraries.matrix.test.timeline.FakeTimeline
import io.element.android.libraries.matrix.ui.components.aMatrixUser
import io.element.android.services.analytics.api.AnalyticsService
import io.element.android.services.analytics.test.FakeAnalyticsService
import io.element.android.tests.testutils.lambda.lambdaRecorder
import io.element.android.tests.testutils.lambda.value
import kotlinx.coroutines.test.runTest
import org.junit.Test
import im.vector.app.features.analytics.plan.CreatedRoom.JoinRule as AnalyticsJoinRule

class DefaultStartDMActionTest {
    @Test
    fun `when dm is found, assert state is updated with given room id`() = runTest {
        val matrixClient = FakeMatrixClient().apply {
            givenFindDmResult(Result.success(A_ROOM_ID))
        }
        val analyticsService = FakeAnalyticsService()
        val action = createStartDMAction(matrixClient, analyticsService)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.execute(aMatrixUser(), true, state)
        assertThat(state.value).isEqualTo(AsyncAction.Success(A_ROOM_ID))
        assertThat(analyticsService.capturedEvents).isEmpty()
    }

    @Test
    fun `when finding the dm fails, assert state is updated with given error`() = runTest {
        val matrixClient = FakeMatrixClient().apply {
            givenFindDmResult(Result.failure(AN_EXCEPTION))
        }
        val analyticsService = FakeAnalyticsService()
        val action = createStartDMAction(matrixClient, analyticsService)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.execute(aMatrixUser(), true, state)
        assertThat(state.value).isEqualTo(AsyncAction.Failure(AN_EXCEPTION))
        assertThat(analyticsService.capturedEvents).isEmpty()
    }

    @Test
    fun `when dm is not found, assert dm is created, state is updated with given room id and analytics get called`() = runTest {
        val matrixClient = FakeMatrixClient().apply {
            givenFindDmResult(Result.success(null))
            givenCreateDmResult(Result.success(A_ROOM_ID))
        }
        val analyticsService = FakeAnalyticsService()
        val action = createStartDMAction(matrixClient, analyticsService)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.execute(aMatrixUser(), true, state)
        assertThat(state.value).isEqualTo(AsyncAction.Success(A_ROOM_ID))
        assertThat(analyticsService.capturedEvents).containsExactly(CreatedRoom(isDM = true, joinRule = AnalyticsJoinRule.Invite))
    }

    @Test
    fun `when dm is not found, and createIfDmDoesNotExist is false, assert dm is not created and state is updated to confirmation state`() = runTest {
        val encryptionService = FakeEncryptionService(
            getUserIdentityResult = { Result.success(null) }
        )
        val matrixClient = FakeMatrixClient(
            encryptionService = encryptionService
        ).apply {
            givenFindDmResult(Result.success(null))
            givenCreateDmResult(Result.success(A_ROOM_ID))
        }
        val analyticsService = FakeAnalyticsService()
        val action = createStartDMAction(matrixClient, analyticsService)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        val matrixUser = aMatrixUser()
        action.execute(matrixUser, false, state)
        assertThat(state.value).isEqualTo(ConfirmingStartDmWithMatrixUser(matrixUser, isUserIdentityUnknown = true))
        assertThat(analyticsService.capturedEvents).isEmpty()
    }

    @Test
    fun `when dm creation fails, assert state is updated with given error`() = runTest {
        val matrixClient = FakeMatrixClient().apply {
            givenFindDmResult(Result.success(null))
            givenCreateDmResult(Result.failure(AN_EXCEPTION))
        }
        val analyticsService = FakeAnalyticsService()
        val action = createStartDMAction(matrixClient, analyticsService)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.execute(aMatrixUser(), true, state)
        assertThat(state.value).isEqualTo(AsyncAction.Failure(AN_EXCEPTION))
        assertThat(analyticsService.capturedEvents).isEmpty()
    }

    @Test
    fun `when user identity fetched and identity unknown`() = runTest {
        val getUserIdentityResult = lambdaRecorder<UserId, Result<IdentityState?>> { _ -> Result.success(null) }
        val encryptionService = FakeEncryptionService(getUserIdentityResult = getUserIdentityResult)
        val matrixClient = FakeMatrixClient(encryptionService = encryptionService).apply {
            givenFindDmResult(Result.success(null))
        }

        val action = createStartDMAction(
            matrixClient = matrixClient,
        )
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)

        action.execute(aMatrixUser(), false, state)

        getUserIdentityResult.assertions().isCalledOnce()
        assertThat(state.value).isEqualTo(ConfirmingStartDmWithMatrixUser(aMatrixUser(), isUserIdentityUnknown = true))
    }

    @Test
    fun `when SessionEnterpriseService disables encryption the DM is created without encryption`() = runTest {
        val createDmLambda = lambdaRecorder<UserId, Boolean, Result<RoomId>> { _, _ -> Result.success(A_ROOM_ID) }
        val matrixClient = FakeMatrixClient().apply {
            givenFindDmResult(Result.success(null))
            createDmResult = createDmLambda
        }

        val action = createStartDMAction(
            matrixClient = matrixClient,
            sessionEnterpriseService = FakeSessionEnterpriseService(isEncryptionDisabledResult = { true })
        )
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)

        val matrixUser = aMatrixUser()
        action.execute(matrixUser = matrixUser, createIfDmDoesNotExist = true, actionState = state)

        createDmLambda.assertions().isCalledOnce().with(
            value(matrixUser.userId),
            // isEncrypted should be false because encryption is disabled
            value(false),
        )

        assertThat(state.value).isEqualTo(AsyncAction.Success(A_ROOM_ID))
    }

    private fun createStartDMAction(
        matrixClient: MatrixClient = FakeMatrixClient(),
        analyticsService: AnalyticsService = FakeAnalyticsService(),
        sessionEnterpriseService: SessionEnterpriseService = FakeSessionEnterpriseService(isEncryptionDisabledResult = { false }),
        newDmSettings: HavenNewDmSettings = FakeHavenNewDmSettings(),
    ): DefaultStartDMAction {
        return DefaultStartDMAction(
            matrixClient = matrixClient,
            analyticsService = analyticsService,
            sessionEnterpriseService = sessionEnterpriseService,
            newDmSettings = newDmSettings,
        )
    }

    // Haven: the new-DM screen

    @Test
    fun `the new-DM screen for another user starts from the server's policy and the remembered owner choice`() = runTest {
        val matrixClient = FakeMatrixClient(
            encryptionService = FakeEncryptionService(getUserIdentityResult = { Result.success(null) })
        ).apply { givenFindDmResult(Result.success(null)) }
        val policy = NewDmEncryptionPolicy(defaultOn = false)
        val action = createStartDMAction(matrixClient, newDmSettings = FakeHavenNewDmSettings(policy = policy, onlyOwner = true))
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.execute(BOB, false, state)
        assertThat(state.value).isEqualTo(
            ConfirmingStartDmWithMatrixUser(BOB, isUserIdentityUnknown = true, encryptionPolicy = policy, canChooseOnlyOwner = true, onlyOwner = true)
        )
    }

    @Test
    fun `only owner creates a private_chat DM, invites in the same call and sends the first message`() = runTest {
        val params = mutableListOf<CreateRoomParameters>()
        val sent = mutableListOf<String>()
        val timeline = FakeTimeline().apply { sendMessageLambda = { body, _, _, _, _ -> sent += body; Result.success(Unit) } }
        val room = FakeJoinedRoom(liveTimeline = timeline)
        val matrixClient = FakeMatrixClient().apply {
            createRoomResult = { params += it; Result.success(A_ROOM_ID) }
            givenGetRoomResult(A_ROOM_ID, room)
        }
        val settings = FakeHavenNewDmSettings()
        val action = createStartDMAction(matrixClient, newDmSettings = settings)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.startWithFirstMessage(aRequest(), "  Hello Bob  ", isEncrypted = true, onlyOwner = true, actionState = state)

        assertThat(state.value).isEqualTo(AsyncAction.Success(A_ROOM_ID))
        val p = params.single()
        assertThat(p.preset).isEqualTo(RoomPreset.PRIVATE_CHAT)
        assertThat(p.isDirect).isTrue()
        assertThat(p.isEncrypted).isTrue()
        assertThat(p.invite).containsExactly(BOB.userId)
        assertThat(sent).containsExactly("Hello Bob")
        room.baseRoom.assertDestroyed()
        assertThat(settings.onlyOwner()).isTrue()
    }

    @Test
    fun `without only owner the DM is trusted_private_chat, so both get full control`() = runTest {
        val params = mutableListOf<CreateRoomParameters>()
        val matrixClient = FakeMatrixClient().apply { createRoomResult = { params += it; Result.success(A_ROOM_ID) } }
        val settings = FakeHavenNewDmSettings(onlyOwner = true)
        val action = createStartDMAction(matrixClient, newDmSettings = settings)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        action.startWithFirstMessage(aRequest(), "Hi", isEncrypted = false, onlyOwner = false, actionState = state)

        assertThat(params.single().preset).isEqualTo(RoomPreset.TRUSTED_PRIVATE_CHAT)
        assertThat(params.single().isEncrypted).isFalse()
        assertThat(settings.onlyOwner()).isFalse()
        assertThat(state.value).isEqualTo(AsyncAction.Success(A_ROOM_ID))
    }

    @Test
    fun `a server that forces encryption wins over the toggle`() = runTest {
        val params = mutableListOf<CreateRoomParameters>()
        val matrixClient = FakeMatrixClient().apply { createRoomResult = { params += it; Result.success(A_ROOM_ID) } }
        val action = createStartDMAction(matrixClient)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        val request = aRequest(policy = NewDmEncryptionPolicy(forcedOnForPrivate = true))
        action.startWithFirstMessage(request, "Hi", isEncrypted = false, onlyOwner = true, actionState = state)
        assertThat(params.single().isEncrypted).isTrue()
    }

    @Test
    fun `failing to create the room goes back to the screen with the draft kept`() = runTest {
        val matrixClient = FakeMatrixClient().apply { createRoomResult = { Result.failure(AN_EXCEPTION) } }
        val analyticsService = FakeAnalyticsService()
        val action = createStartDMAction(matrixClient, analyticsService)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        val request = aRequest()
        action.startWithFirstMessage(request, "Hi", isEncrypted = false, onlyOwner = true, actionState = state)
        assertThat(state.value).isEqualTo(request.copy(onlyOwner = true, draft = "Hi", isEncrypted = false, sendFailed = true))
        assertThat(analyticsService.capturedEvents).isEmpty()
    }

    @Test
    fun `a DM with yourself never uses only owner`() = runTest {
        val params = mutableListOf<CreateRoomParameters>()
        val matrixClient = FakeMatrixClient().apply { createRoomResult = { params += it; Result.success(A_ROOM_ID) } }
        val action = createStartDMAction(matrixClient)
        val state = mutableStateOf<AsyncAction<RoomId>>(AsyncAction.Uninitialized)
        val request = ConfirmingStartDmWithMatrixUser(aMatrixUser(), isUserIdentityUnknown = false, canChooseOnlyOwner = false)
        action.startWithFirstMessage(request, "Note", isEncrypted = true, onlyOwner = true, actionState = state)
        assertThat(params.single().preset).isEqualTo(RoomPreset.TRUSTED_PRIVATE_CHAT)
    }

    private fun aRequest(policy: NewDmEncryptionPolicy = NewDmEncryptionPolicy()) =
        ConfirmingStartDmWithMatrixUser(BOB, isUserIdentityUnknown = false, encryptionPolicy = policy, canChooseOnlyOwner = true)

    private class FakeHavenNewDmSettings(
        private val policy: NewDmEncryptionPolicy = NewDmEncryptionPolicy(),
        private var onlyOwner: Boolean = false,
    ) : HavenNewDmSettings {
        override suspend fun encryptionPolicy() = policy
        override suspend fun onlyOwner() = onlyOwner
        override suspend fun setOnlyOwner(onlyOwner: Boolean) {
            this.onlyOwner = onlyOwner
        }
    }

    private companion object {
        val BOB = aMatrixUser(id = "@bob:server.org", displayName = "Bob")
    }
}
