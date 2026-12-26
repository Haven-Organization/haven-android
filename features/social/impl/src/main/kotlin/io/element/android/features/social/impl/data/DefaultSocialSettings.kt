/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.api.SocialSettings
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONObject
import timber.log.Timber

/**
 * Social's settings, where Haven Desktop keeps them: its account-level settings (Element Web's `im.vector.web.settings`
 * account data), so they're the same on every device, unless this one uses its own (HavenAccountDataStore.deviceOnly).
 */
@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultSocialSettings(
    private val accountData: HavenAccountDataStore,
    @SessionCoroutineScope sessionScope: CoroutineScope,
) : SocialSettings {
    private val _crossPostReplies = MutableStateFlow(true)
    override val crossPostReplies: StateFlow<Boolean> = _crossPostReplies.asStateFlow()
    private val _openRoomsAsSocial = MutableStateFlow(false)
    override val openRoomsAsSocial: StateFlow<Boolean> = _openRoomsAsSocial.asStateFlow()

    init {
        // Read again whenever the device switches between its own settings and the shared ones
        sessionScope.launch {
            accountData.deviceOnly.collectLatest {
                accountData.read(HavenAccountData.ELEMENT_WEB_SETTINGS)
                    .onSuccess { settings ->
                        _crossPostReplies.value = settings?.crossPostReplies() ?: true
                        _openRoomsAsSocial.value = settings?.optBoolean(OPEN_ROOMS_AS_SOCIAL, false) ?: false
                    }
            }
        }
    }

    // Changes the latest settings, keeping everything else in them (Haven Desktop's other settings)
    override suspend fun setCrossPostReplies(enabled: Boolean): Result<Unit> =
        accountData.change(HavenAccountData.ELEMENT_WEB_SETTINGS) { settings -> (settings ?: JSONObject()).put(CROSS_POST_REPLIES, enabled) }
            .map { _crossPostReplies.value = enabled }
            .onFailure { Timber.w(it, "Couldn't save Social's settings") }

    override suspend fun setOpenRoomsAsSocial(enabled: Boolean): Result<Unit> =
        accountData.change(HavenAccountData.ELEMENT_WEB_SETTINGS) { settings -> (settings ?: JSONObject()).put(OPEN_ROOMS_AS_SOCIAL, enabled) }
            .map { _openRoomsAsSocial.value = enabled }
            .onFailure { Timber.w(it, "Couldn't save Social's settings") }

    private fun JSONObject.crossPostReplies(): Boolean = if (has(CROSS_POST_REPLIES)) optBoolean(CROSS_POST_REPLIES, true) else true

    private companion object {
        const val CROSS_POST_REPLIES = "Social.crossPostReplies"
        const val OPEN_ROOMS_AS_SOCIAL = "Social.openRoomsAsSocial"
    }
}
