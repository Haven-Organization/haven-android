/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

import androidx.compose.runtime.Composable

/** Haven: the parts of Settings > Apps about widget and game apps. */
interface HavenAppSettingsUi {
    /** A widget or game app's own settings. [onRemoved] is called when it's no longer in the user's apps. */
    @Composable
    fun AppSettings(appId: String, onRemoved: () -> Unit)

    /** What games keep in the user's account, and the device cache of their files. */
    @Composable
    fun GameData()
}
