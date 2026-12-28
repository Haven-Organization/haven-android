/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.flow.Flow

/** Haven: which joined rooms are Social profiles and groups, for the room list (its Social space, its Social pages). */
interface SocialRoomIndex {
    /** The joined profile and group rooms, looked up (again) when collected. */
    val socialRoomIds: Flow<Set<RoomId>>

    /** Haven: whether [socialRoomIds] has been looked up at least once (before then it may be empty for now). */
    val hasScannedRooms: Flow<Boolean> get() = kotlinx.coroutines.flow.flowOf(true)

    /** Whether [roomId] is a profile or group room the user has joined; Social itself turned off counts as no. */
    suspend fun isJoinedSocialRoom(roomId: RoomId): Boolean
}
