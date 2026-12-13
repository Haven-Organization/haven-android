/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.api.picker

import kotlinx.coroutines.flow.Flow

/**
 * Haven: the emoji and sticker pickers' settings button, like Haven Desktop's at the end of the rail. The pickers are shown
 * from many screens, so they ask here and the logged-in flow opens Settings > Emoji & Stickers.
 */
interface EmojiSettingsOpener {
    /** One for each press of the button. */
    val requests: Flow<Unit>

    fun open()
}
