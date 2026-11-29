/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.haven

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.htmlrenderer.api.MentionPillExtras
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.RoomMember
import io.element.android.libraries.matrix.api.user.MatrixUser
import io.element.android.libraries.matrix.ui.formattedname.FormattedName
import io.element.android.libraries.textcomposer.mentions.MentionPillProfiles
import kotlinx.coroutines.flow.StateFlow

/**
 * Haven: the [MentionPillExtras] of Element's Compose renderer, from the same lookups as the legacy renderer's pills
 * ([MentionPillProfiles]): avatars, global profile names for users the room has no name for, and formatted display
 * names (MSC4589) from [roomId]'s member events (else profiles).
 *
 * [members] are the room's members; null outside a room (e.g. Social), where every pill uses the user's global profile.
 */
@Stable
class HavenMentionPillExtras(
    private val pillProfiles: MentionPillProfiles,
    private val roomId: RoomId?,
    private val members: State<Map<UserId, RoomMember>>?,
    private val profiles: State<Map<UserId, MatrixUser>>,
    private val formattedNamesUpdates: State<Int>,
) : MentionPillExtras {
    override fun fallbackName(userId: UserId): String? = profileOf(userId)?.displayName?.takeIf { it.isNotBlank() }

    override fun avatar(userId: UserId, name: String?): AvatarData {
        val url = profileOf(userId)?.avatarUrl ?: members?.value?.get(userId)?.avatarUrl
        return AvatarData(userId.value, name, url, AvatarSize.TimelineSender)
    }

    override fun formattedName(userId: UserId, displayName: String): FormattedName? {
        // Read, so the pill shows it once it has come in
        formattedNamesUpdates.value
        return pillProfiles.formattedName(roomId, userId, displayName)
    }

    /**
     * [userId]'s global profile when the room has no name or avatar for them (or there's no room), looked up on first use.
     * The profiles are read as state, so pills update when it comes in.
     */
    private fun profileOf(userId: UserId): MatrixUser? {
        val known = profiles.value[userId]
        val roomMembers = members?.value
        if (roomMembers == null) {
            pillProfiles.profile(userId)
            return known
        }
        val member = roomMembers[userId]
        if (member != null && (member.displayName != null || member.avatarUrl != null)) return null
        pillProfiles.fallbackProfile(userId, roomMembers)
        return known
    }
}

/** Haven: [HavenMentionPillExtras] for a screen: [membersFlow] for a room's members, or null outside a room. */
@Composable
fun rememberHavenMentionPillExtras(
    pillProfiles: MentionPillProfiles,
    roomId: RoomId?,
    membersFlow: StateFlow<Map<UserId, RoomMember>>?,
): HavenMentionPillExtras {
    val members = membersFlow?.collectAsState()
    val profiles = pillProfiles.profiles.collectAsState()
    val formattedNamesUpdates = pillProfiles.formattedNamesUpdates.collectAsState()
    return remember(pillProfiles, roomId, members, profiles, formattedNamesUpdates) {
        HavenMentionPillExtras(pillProfiles, roomId, members, profiles, formattedNamesUpdates)
    }
}
