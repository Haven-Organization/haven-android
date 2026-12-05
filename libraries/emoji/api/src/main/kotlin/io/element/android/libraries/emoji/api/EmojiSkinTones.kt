/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.api

/** Haven: emoji in the user's chosen skin tone (Settings' emoji skin tone), for those shown outside the picker. */
fun interface EmojiSkinTones {
    /**
     * [emojis] in the skin tone of [modifierHex] (its Fitzpatrick modifier, such as `1F3FB`), those that have it. Others,
     * and ones already in a skin tone, are as they were; all of them for a null [modifierHex].
     */
    suspend fun apply(emojis: List<String>, modifierHex: String?): List<String>
}
