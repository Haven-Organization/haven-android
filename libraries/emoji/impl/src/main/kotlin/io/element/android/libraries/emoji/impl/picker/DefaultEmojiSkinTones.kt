/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.impl.picker

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.emojibasebindings.Emoji
import io.element.android.libraries.emoji.api.EmojiSkinTones
import io.element.android.libraries.emoji.impl.EmojibaseProvider
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultEmojiSkinTones(
    private val emojibaseProvider: EmojibaseProvider,
) : EmojiSkinTones {
    private val mutex = Mutex()
    private var byUnicode: Map<String, Emoji>? = null

    override suspend fun apply(emojis: List<String>, modifierHex: String?): List<String> {
        if (modifierHex == null || emojis.isEmpty()) return emojis
        val known = mutex.withLock {
            byUnicode ?: emojibaseProvider.getStore().allEmojis
                .filter { !it.skins.isNullOrEmpty() }
                .associateBy { it.unicode.withoutVariationSelector() }
                .also { byUnicode = it }
        }
        return emojis.map { emoji -> known[emoji.withoutVariationSelector()]?.withSkinTone(modifierHex)?.unicode ?: emoji }
    }

    // The same emoji is written with or without it (such as the suggested 👍️)
    private fun String.withoutVariationSelector() = replace("️", "")
}
