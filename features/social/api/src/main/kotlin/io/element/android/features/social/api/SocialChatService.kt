/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.JoinedRoom
import kotlinx.coroutines.flow.Flow

/**
 * Who may post in a profile or group, as offered when creating one and in its settings (as in Haven Desktop):
 * - [Anyone]: every member posts.
 * - [Trusted]: only the owner (of a profile) and trusted members post; everyone else chats.
 * - [Closed]: only they can send anything at all. Servers enforce this one, so replies are blocked too.
 */
enum class SocialPostingMode { Anyone, Trusted, Closed }

/** A profile or group's posting setup, for its settings. */
data class SocialPostingState(
    val isProfile: Boolean,
    /** The room's posting choice, or null when it hasn't made one (see [SocialChatService]). */
    val mode: SocialPostingMode?,
    /** The level posting takes: the room's own, or what it behaves as without one. */
    val rootPostLevel: Int,
    /** The level members start at. */
    val usersDefault: Int,
)

/** Posts and chat in profile and group rooms (Haven Desktop's socialChat.ts). */
interface SocialChatService {
    /**
     * [room] as a profile or group's chat: its live timeline shows only the chat (everything but posts and their
     * thread replies), and what's sent from it is marked as chat. [room] must be its own instance, used for nothing else.
     */
    fun chatRoom(room: JoinedRoom): JoinedRoom

    /** The room's posting setup, as it changes; null for a room that isn't a profile or group. */
    fun postingState(roomId: RoomId): Flow<SocialPostingState?>

    /** Saves a posting choice, keeping every other power level. */
    suspend fun setPostingMode(roomId: RoomId, mode: SocialPostingMode): Result<Unit>

    /** Saves the level posting takes (Roles & Permissions), keeping every other power level. */
    suspend fun setRootPostLevel(roomId: RoomId, level: Int): Result<Unit>
}
