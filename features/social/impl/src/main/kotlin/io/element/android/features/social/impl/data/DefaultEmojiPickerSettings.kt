/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.emoji.api.imagepacks.EmojiPickerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONObject
import timber.log.Timber

/**
 * The pickers' account settings, where Haven Desktop keeps them: Element Web's `im.vector.web.settings` account data, like
 * Social's (so this device can have its own, see HavenAccountDataStore.deviceOnly).
 */
@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultEmojiPickerSettings(
    private val accountData: HavenAccountDataStore,
    @SessionCoroutineScope sessionScope: CoroutineScope,
) : EmojiPickerSettings {
    private val _groupByRoom = MutableStateFlow(true)
    override val groupByRoom: StateFlow<Boolean> = _groupByRoom.asStateFlow()

    init {
        // Read again whenever the device switches between its own settings and the shared ones
        sessionScope.launch { accountData.deviceOnly.collectLatest { refresh() } }
    }

    override suspend fun refresh() {
        accountData.read(HavenAccountData.ELEMENT_WEB_SETTINGS).onSuccess { settings -> _groupByRoom.value = settings.groupByRoom() }
    }

    // Changes the latest settings, keeping everything else in them (Haven Desktop's other settings)
    override suspend fun setGroupByRoom(byRoom: Boolean): Result<Unit> =
        accountData.change(HavenAccountData.ELEMENT_WEB_SETTINGS) { settings ->
            (settings ?: JSONObject()).put(GROUPING, if (byRoom) BY_ROOM else BY_PACK)
        }
            .map { _groupByRoom.value = byRoom }
            .onFailure { Timber.w(it, "Couldn't save the picker's grouping") }

    // Anything but "pack" is the default, by room
    private fun JSONObject?.groupByRoom(): Boolean = this?.optString(GROUPING) != BY_PACK

    private companion object {
        const val GROUPING = "Haven.emojiPickerGrouping"
        const val BY_ROOM = "room"
        const val BY_PACK = "pack"
    }
}
