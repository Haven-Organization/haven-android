/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.htmlrenderer.api

import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.ui.formattedname.FormattedName

/**
 * Haven: what a user pill shows besides its name, like Haven Desktop's pills (and the legacy renderer's): the user's
 * avatar, their global profile's name when the room has none for them (e.g. they aren't in it), and their formatted
 * display name (MSC4589).
 *
 * Each of these reads snapshot state (and may start a lookup), so it's meant to be called from a `derivedStateOf` block:
 * pills update when what they show comes in.
 */
@Stable
interface MentionPillExtras {
    /** [userId]'s name when the room has none for them: their global profile's, once looked up; null otherwise. */
    fun fallbackName(userId: UserId): String?

    /** The pill's avatar: [userId]'s picture, or else the initial of [name]. */
    fun avatar(userId: UserId, name: String?): AvatarData?

    /** [userId]'s formatted display name when they're shown as [displayName], if they have one. */
    fun formattedName(userId: UserId, displayName: String): FormattedName?
}

/** The [MentionPillExtras] of the screen; none by default, so pills show only their name. */
val LocalMentionPillExtras = staticCompositionLocalOf<MentionPillExtras?> { null }
