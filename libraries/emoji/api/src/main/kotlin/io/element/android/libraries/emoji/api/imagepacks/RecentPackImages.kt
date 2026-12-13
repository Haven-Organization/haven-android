/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.api.imagepacks

/** One custom emoji or sticker picked, by its image, and how many times it has been. */
data class RecentPackImage(val mxc: String, val total: Int)

/**
 * Haven: the custom emoji and stickers picked in the pickers, for their Frequently Used sections, like Haven Desktop's
 * (`Haven.recentPackImages` in its account settings). Kept apart from the recent emoji (`m.recent_emoji`), which other
 * clients read too and which only has room for real emoji.
 */
interface RecentPackImages {
    /** The custom emoji or stickers picked, most used first, then most recently used. */
    suspend fun get(usage: ImageUsage): List<RecentPackImage>

    /** Records [mxc] as picked just now (in the background). */
    fun add(usage: ImageUsage, mxc: String)
}
