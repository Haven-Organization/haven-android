/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.libraries.matrix.api.media.MediaSource

/** A game shared as a file in a room. */
data class GameInMessage(
    val roomId: String,
    val roomName: String?,
    val eventId: String,
    val source: MediaSource,
    val fileName: String,
    val mimeType: String?,
    val size: Long?,
)

/** Haven: adding a game to the user's Apps, like Haven Desktop's AddGameToAppsButton. */
interface GameAppAdder {
    /**
     * Reads the game and adds it, asking how for one whose file is encrypted. Shows an error itself when it couldn't be
     * added.
     */
    suspend fun add(game: GameInMessage, prompts: HavenAppPrompts)
}
