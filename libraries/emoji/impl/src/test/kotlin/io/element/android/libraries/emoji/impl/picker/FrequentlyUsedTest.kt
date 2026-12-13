/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.impl.picker

import com.google.common.truth.Truth.assertThat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Face
import io.element.android.emojibasebindings.Emoji
import io.element.android.emojibasebindings.EmojiSkin
import io.element.android.libraries.emoji.api.imagepacks.ImagePack
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.PackImage
import io.element.android.libraries.emoji.api.imagepacks.PackRef
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImage
import kotlinx.collections.immutable.persistentListOf
import org.junit.Test

/** Haven: Frequently Used with custom emoji and stickers in it, like Haven Desktop. */
class FrequentlyUsedTest {
    private fun emoji(unicode: String) = Emoji(unicode, unicode, null, persistentListOf(), unicode, null)

    private fun image(url: String) = PackImage(
        pack = PackRef("!r", "p"),
        shortcode = url.substringAfterLast('/'),
        url = url,
        body = null,
        usages = ImageUsage.entries.toSet(),
        infoJson = null,
        mimetype = null,
        isAnimated = false,
        animatedFlag = null,
    )

    private fun List<RecentItem>.names() = map {
        when (it) {
            is RecentItem.Unicode -> it.emoji.unicode
            is RecentItem.Image -> it.image.shortcode
        }
    }

    @Test
    fun `standard and custom emoji are merged by how many times each was picked, the standard one first on a tie`() {
        val merged = mergeRecents(
            unicode = listOf(emoji("😀") to 5, emoji("👍") to 2),
            images = listOf(image("mxc://s/cat") to 3, image("mxc://s/dog") to 2),
        )
        assertThat(merged.names()).containsExactly("😀", "cat", "👍", "dog").inOrder()
    }

    @Test
    fun `an emoji is there once, even when it was picked with and without its skin tone`() {
        val thumbsUp = Emoji("1F44D", "thumbs up", null, persistentListOf(), "👍", persistentListOf(EmojiSkin("1F44D-1F3FB", "thumbs up: light skin tone", "👍🏻")))
        val categories = listOf(EmojiCategory(titleId = 0, icon = IconSource.Vector(Icons.Default.Face), emojis = persistentListOf(thumbsUp)))
        val pages = buildPickerPages(
            categories = categories,
            packs = emptyList(),
            recents = HavenRecents(unicode = listOf("👍" to 3, "👍🏻" to 2), images = emptyList()),
            // The chosen skin tone turns 👍 into 👍🏻
            skinTone = { it.withSkinTone("1F3FB") },
        )
        val recent = pages.first() as PickerPage.Recent
        assertThat(recent.items.names()).containsExactly("👍🏻")
        assertThat(mergeRecents(listOf(emoji("a") to 2, emoji("a") to 1), emptyList()).names()).containsExactly("a")
    }

    @Test
    fun `at most the limit`() {
        val merged = mergeRecents(
            unicode = (1..30).map { emoji("e$it") to 1 },
            images = (1..30).map { image("mxc://s/i$it") to 1 },
        )
        assertThat(merged).hasSize(RECENT_LIMIT)
        assertThat(merged.all { it is RecentItem.Unicode }).isTrue()
    }

    @Test
    fun `a custom emoji shows only when its pack is in the picker, taken from there`() {
        val cat = image("mxc://s/cat")
        val packs = listOf(ImagePack(PackRef("!r", "p"), "Pack", iconUrl = null, roomName = null, images = listOf(cat)))
        val resolved = resolveRecentImages(listOf(RecentPackImage("mxc://s/gone", 9), RecentPackImage("mxc://s/cat", 2)), packs)
        assertThat(resolved).containsExactly(cat to 2)
    }
}
