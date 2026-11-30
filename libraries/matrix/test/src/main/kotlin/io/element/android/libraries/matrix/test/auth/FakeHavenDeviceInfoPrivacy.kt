/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.test.auth

import io.element.android.libraries.matrix.api.auth.HavenDeviceInfoPrivacy
import kotlinx.coroutines.flow.MutableStateFlow

class FakeHavenDeviceInfoPrivacy(
    hideForNextLogin: Boolean = false,
    private val hiddenUserIds: MutableSet<String> = mutableSetOf(),
) : HavenDeviceInfoPrivacy {
    override val hideForNextLogin = MutableStateFlow(hideForNextLogin)

    override fun setHideForNextLogin(hide: Boolean) {
        hideForNextLogin.value = hide
    }

    override fun isHidden(userId: String) = userId in hiddenUserIds

    override fun setHidden(userId: String, hidden: Boolean) {
        if (hidden) hiddenUserIds += userId else hiddenUserIds -= userId
    }

    override val isHiddenForAny get() = hideForNextLogin.value || hiddenUserIds.isNotEmpty()
}
