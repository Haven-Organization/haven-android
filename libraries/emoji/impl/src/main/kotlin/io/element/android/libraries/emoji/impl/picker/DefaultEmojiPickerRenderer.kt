/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.emoji.impl.picker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import chat.schildi.lib.preferences.ScPrefs
import chat.schildi.lib.preferences.value
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import io.element.android.emojibasebindings.Emoji
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.emoji.api.imagepacks.EmojiPickerSettings
import io.element.android.libraries.emoji.api.imagepacks.ImagePack
import io.element.android.libraries.emoji.api.imagepacks.ImagePackService
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.PackImage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImages
import io.element.android.libraries.emoji.api.picker.EmojiPickerRenderer
import io.element.android.libraries.emoji.api.picker.EmojiPickerState
import io.element.android.libraries.emoji.api.picker.EmojiSettingsOpener
import io.element.android.libraries.emoji.impl.recentemojis.recentEmojiTotals
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

@Inject
@ContributesBinding(SessionScope::class)
class DefaultEmojiPickerRenderer(
    // Haven: custom emoji and stickers
    private val imagePackService: ImagePackService,
    private val pickerSettings: EmojiPickerSettings,
    // Haven: Frequently Used with custom emoji and stickers, and the rail's settings button
    private val recentPackImages: RecentPackImages,
    private val matrixClient: MatrixClient,
    private val settingsOpener: EmojiSettingsOpener,
) : EmojiPickerRenderer {
    @Composable
    override fun Render(
        state: EmojiPickerState,
        onSelectEmoji: (Emoji) -> Unit,
        onSelectCustomEmoji: (String) -> Unit, // SC
        selectedEmojis: ImmutableSet<String>,
        modifier: Modifier,
        onBackspace: (() -> Unit)?,
        contentDescription: @Composable (Emoji, Boolean) -> String,
        roomId: RoomId?,
        onSelectPackImage: ((PackImage) -> Unit)?,
    ) {
        // Haven: the room's and the favorite packs, unless the custom emoji picker is turned off
        val packsEnabled = onSelectPackImage != null && !ScPrefs.HAVEN_DISABLE_CUSTOM_EMOJI_PICKER.value()
        val packsUpdate by imagePackService.updates.collectAsState()
        val packs by produceState<ImmutableList<ImagePack>>(persistentListOf(), roomId, packsEnabled, packsUpdate) {
            value = if (packsEnabled) imagePackService.packsFor(roomId, ImageUsage.Emoticon).toImmutableList() else persistentListOf()
        }
        val packsByRoom by pickerSettings.groupByRoom.collectAsState()
        // Haven: read once, when the picker opens, so picking something doesn't reshuffle it
        val recents by produceState<HavenRecents?>(null, packsEnabled) {
            value = if (packsEnabled) HavenRecents(matrixClient.recentEmojiTotals(), recentPackImages.get(ImageUsage.Emoticon)) else null
        }
        // Haven: changed on another device meanwhile, maybe
        LaunchedEffect(Unit) { pickerSettings.refresh() }
        if (state is DefaultEmojiPickerState) {
            androidx.compose.runtime.CompositionLocalProvider(LocalImagePackService provides imagePackService) {
            EmojiPickerView(
                state = state,
                onSelectEmoji = onSelectEmoji,
                onSelectCustomEmoji = onSelectCustomEmoji, // SC
                selectedEmojis = selectedEmojis,
                contentDescription = contentDescription,
                modifier = modifier,
                onBackspace = onBackspace,
                packs = if (packsEnabled) packs else persistentListOf(),
                onSelectPackImage = { image ->
                    recentPackImages.add(ImageUsage.Emoticon, image.url)
                    onSelectPackImage?.invoke(image)
                },
                packsByRoom = packsByRoom,
                onOpenSettings = settingsOpener::open.takeIf { onSelectPackImage != null },
                recents = recents,
            )
            }
        } else {
            error("Unsupported state type: ${state::class.java}")
        }
    }

    @Composable
    override fun RenderStickers(
        roomId: RoomId?,
        onSelectSticker: (PackImage) -> Unit,
        modifier: Modifier,
    ) {
        if (ScPrefs.HAVEN_DISABLE_CUSTOM_EMOJI_PICKER.value()) return
        val byRoom by pickerSettings.groupByRoom.collectAsState()
        LaunchedEffect(Unit) { pickerSettings.refresh() }
        val recentStickers by produceState<List<RecentPackImage>?>(null) { value = recentPackImages.get(ImageUsage.Sticker) }
        androidx.compose.runtime.CompositionLocalProvider(LocalImagePackService provides imagePackService) {
            StickerPickerView(
                roomId = roomId,
                imagePackService = imagePackService,
                onSelectSticker = { image ->
                    recentPackImages.add(ImageUsage.Sticker, image.url)
                    onSelectSticker(image)
                },
                modifier = modifier,
                byRoom = byRoom,
                onOpenSettings = settingsOpener::open,
                recentStickers = recentStickers,
            )
        }
    }
}
