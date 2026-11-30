/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.api.auth

import kotlinx.coroutines.flow.StateFlow

/**
 * Haven: "Hide device info from server", an option of the login screen. An account logged in to with it isn't sent a user
 * agent, then or later, nor is the app or device put in its device's name.
 */
interface HavenDeviceInfoPrivacy {
    /** Whether the option is on, for the next login. It's off again once that's done. */
    val hideForNextLogin: StateFlow<Boolean>

    fun setHideForNextLogin(hide: Boolean)

    /** Whether the account was logged in to with the option on. */
    fun isHidden(userId: String): Boolean

    fun setHidden(userId: String, hidden: Boolean)

    /** For requests that could be to the server of any account, or of the next login: whether it's on for any of them. */
    val isHiddenForAny: Boolean
}
