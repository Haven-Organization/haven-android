/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.designsystem.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Haven: shown in the room picker (Forward to / Send to) under its search field: the Forward screen's Body, Image/Video
 * and Other options.
 */
val LocalHavenRoomSelectHeader = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }
