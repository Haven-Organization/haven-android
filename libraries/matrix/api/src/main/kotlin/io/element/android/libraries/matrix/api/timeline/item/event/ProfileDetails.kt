/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.api.timeline.item.event

import androidx.compose.runtime.Immutable
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.user.DisplayedStatus
import io.element.android.libraries.matrix.api.user.MatrixUser

@Immutable
sealed interface ProfileDetails {
    data object Unavailable : ProfileDetails

    data object Pending : ProfileDetails

    data class Ready(
        val displayName: String?,
        val displayNameAmbiguous: Boolean,
        val avatarUrl: String?,
        val displayedStatus: DisplayedStatus?,
    ) : ProfileDetails

    data class Error(
        val message: String
    ) : ProfileDetails
}

/**
 * Returns a disambiguated display name for the user.
 * If the display name is null, or profile is not Ready, the user ID is returned.
 * If the display name is ambiguous, the user ID is appended in parentheses.
 * Otherwise, the display name is returned.
 */
fun ProfileDetails.getDisambiguatedDisplayName(userId: UserId): String {
    return when (this) {
        is ProfileDetails.Ready -> when {
            displayName == null -> userId.value
            displayNameAmbiguous -> "$displayName ($userId)"
            else -> displayName
        }
        ProfileDetails.Unavailable,
        ProfileDetails.Pending,
        is ProfileDetails.Error -> userId.value
    }
}

fun ProfileDetails.getDisplayName(): String? {
    return when (this) {
        is ProfileDetails.Ready -> displayName
        ProfileDetails.Unavailable,
        ProfileDetails.Pending,
        is ProfileDetails.Error -> null
    }
}

fun ProfileDetails.getAvatarUrl(): String? {
    return when (this) {
        is ProfileDetails.Ready -> avatarUrl
        ProfileDetails.Unavailable,
        ProfileDetails.Pending,
        is ProfileDetails.Error -> null
    }
}

fun ProfileDetails.toMatrixUser(userId: UserId): MatrixUser {
    return when (this) {
        is ProfileDetails.Ready -> MatrixUser(
            userId = userId,
            displayName = displayName,
            avatarUrl = avatarUrl,
            displayedStatus = displayedStatus,
        )
        ProfileDetails.Unavailable,
        ProfileDetails.Pending,
        is ProfileDetails.Error -> MatrixUser(
            userId = userId,
            displayName = null,
            avatarUrl = null,
            displayedStatus = null,
        )
    }
}

/**
 * Haven: the sender's profile as shown for a message sent with the MSC4144 per-message [profile], like Haven Desktop: its
 * name and avatar in place of the sender's. With a name of its own, the sender's ID is always shown beside it (as for an
 * ambiguous name), so that it can't pass for someone else.
 */
fun ProfileDetails.withPerMessageProfile(profile: PerMessageProfile?): ProfileDetails {
    if (profile == null) return this
    val ready = this as? ProfileDetails.Ready
    val avatarUrl = when {
        profile.avatarUrl != null -> profile.avatarUrl
        profile.avatarRemoved -> null
        else -> ready?.avatarUrl
    }
    return if (profile.displayName != null) {
        ProfileDetails.Ready(displayName = profile.displayName, displayNameAmbiguous = true, avatarUrl = avatarUrl, displayedStatus = null)
    } else if (ready != null) {
        ready.copy(avatarUrl = avatarUrl)
    } else if (profile.avatarUrl != null) {
        ProfileDetails.Ready(displayName = null, displayNameAmbiguous = false, avatarUrl = avatarUrl, displayedStatus = null)
    } else {
        this
    }
}
