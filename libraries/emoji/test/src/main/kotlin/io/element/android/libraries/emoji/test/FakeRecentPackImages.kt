/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.test

import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImages
import io.element.android.libraries.emoji.api.picker.EmojiSettingsOpener
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

class FakeRecentPackImages(private val recents: Map<ImageUsage, List<RecentPackImage>> = emptyMap()) : RecentPackImages {
    val added = mutableListOf<Pair<ImageUsage, String>>()

    override suspend fun get(usage: ImageUsage): List<RecentPackImage> = recents[usage].orEmpty()

    override fun add(usage: ImageUsage, mxc: String) {
        added += usage to mxc
    }
}

class FakeEmojiSettingsOpener : EmojiSettingsOpener {
    var opened = 0
    override val requests: Flow<Unit> = MutableSharedFlow()

    override fun open() {
        opened++
    }
}
