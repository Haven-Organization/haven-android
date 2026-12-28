/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl

import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.social.api.HavenApp
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.SocialRoomIndex
import io.element.android.features.social.impl.data.SocialRepository
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

@ContributesBinding(SessionScope::class)
class DefaultSocialRoomIndex(
    private val matrixClient: MatrixClient,
    private val repository: SocialRepository,
    private val appsService: HavenAppsService,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
) : SocialRoomIndex {
    override val socialRoomIds: Flow<Set<RoomId>> = repository.socialRooms
        .map { rooms -> rooms.mapTo(HashSet()) { it.roomId } }
        .distinctUntilChanged()
        // The list is only built when Social has been opened: look the rooms up for the room list too
        .onStart { sessionScope.launch { repository.refreshSocialRooms() } }

    override val hasScannedRooms: Flow<Boolean> = repository.hasScannedRooms

    override suspend fun isJoinedSocialRoom(roomId: RoomId): Boolean {
        if (!appsService.appPreferences.value.isShown(HavenApp.Social.id)) return false
        if (matrixClient.getRoomInfo(roomId).getOrNull()?.currentUserMembership != CurrentUserMembership.JOINED) return false
        return repository.roomKind(roomId) != null
    }
}
