/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package chat.schildi.preferences.tweaks

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Haven: lets a settings page's content show a page of its own under the same top bar, e.g. Settings → Apps showing
 * one app's settings: its [title] in place of the page's, and the bar's back arrow (and the system back) going back to
 * the page ([onBack]) instead of leaving it.
 */
@Stable
class ScPageOverride {
    var title by mutableStateOf<String?>(null)
    var onBack by mutableStateOf<(() -> Unit)?>(null)
}

val LocalScPageOverride = staticCompositionLocalOf<ScPageOverride?> { null }
