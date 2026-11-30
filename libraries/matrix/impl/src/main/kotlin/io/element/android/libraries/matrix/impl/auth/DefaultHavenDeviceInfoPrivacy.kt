/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.auth

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.auth.HavenDeviceInfoPrivacy
import io.element.android.libraries.sessionstorage.api.observer.SessionListener
import io.element.android.libraries.sessionstorage.api.observer.SessionObserver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultHavenDeviceInfoPrivacy(
    @ApplicationContext context: Context,
    sessionObserver: SessionObserver,
) : HavenDeviceInfoPrivacy {
    // Not a DataStore: it's read while requests are made. Kept as login can outlive the process (the browser is in front).
    private val preferences = context.getSharedPreferences("haven_device_info_privacy", Context.MODE_PRIVATE)
    private val lock = Any()

    private val _hideForNextLogin = MutableStateFlow(preferences.getBoolean(KEY_NEXT_LOGIN, false))
    override val hideForNextLogin: StateFlow<Boolean> = _hideForNextLogin.asStateFlow()

    @Volatile
    private var hiddenUserIds: Set<String> = preferences.getStringSet(KEY_USER_IDS, null).orEmpty().toSet()

    init {
        sessionObserver.addListener(object : SessionListener {
            override suspend fun onSessionDeleted(userId: String, wasLastSession: Boolean) = setHidden(userId, false)
        })
    }

    override fun setHideForNextLogin(hide: Boolean) {
        _hideForNextLogin.value = hide
        preferences.edit { putBoolean(KEY_NEXT_LOGIN, hide) }
    }

    override fun isHidden(userId: String): Boolean = userId in hiddenUserIds

    override fun setHidden(userId: String, hidden: Boolean) = synchronized(lock) {
        hiddenUserIds = if (hidden) hiddenUserIds + userId else hiddenUserIds - userId
        preferences.edit(commit = true) { putStringSet(KEY_USER_IDS, hiddenUserIds) }
    }

    override val isHiddenForAny: Boolean get() = _hideForNextLogin.value || hiddenUserIds.isNotEmpty()

    private companion object {
        const val KEY_NEXT_LOGIN = "hide_for_next_login"
        const val KEY_USER_IDS = "hidden_user_ids"
    }
}
