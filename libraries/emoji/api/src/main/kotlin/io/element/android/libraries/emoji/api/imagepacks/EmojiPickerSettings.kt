/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.api.imagepacks

import kotlinx.coroutines.flow.StateFlow

/** Haven: the emoji and sticker pickers' settings that are kept with the account, like Haven Desktop's. */
interface EmojiPickerSettings {
    /**
     * Haven Desktop's "Group emoji & stickers in picker by" (`Haven.emojiPickerGrouping`): by room (true, the default), with
     * one rail button for each room and its packs together, or by pack, one button each.
     */
    val groupByRoom: StateFlow<Boolean>

    suspend fun setGroupByRoom(byRoom: Boolean): Result<Unit>

    /** Reads them again, for a change made on another device. */
    suspend fun refresh()
}
