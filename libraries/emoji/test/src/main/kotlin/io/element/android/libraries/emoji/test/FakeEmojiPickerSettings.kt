/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.test

import io.element.android.libraries.emoji.api.imagepacks.EmojiPickerSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FakeEmojiPickerSettings(groupByRoom: Boolean = true) : EmojiPickerSettings {
    private val _groupByRoom = MutableStateFlow(groupByRoom)
    override val groupByRoom: StateFlow<Boolean> = _groupByRoom

    override suspend fun setGroupByRoom(byRoom: Boolean): Result<Unit> = Result.success(Unit).also { _groupByRoom.value = byRoom }

    override suspend fun refresh() = Unit
}
