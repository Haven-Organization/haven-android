/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.api

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Haven: told what the media viewer shows, for controls drawn over it (Social's Media tab: the shown item's post).
 * [onPage]: the page shown, counted as the viewer does, from the end of an [MediaViewerEntryPoint.Params.EventGallery]'s
 * items. [onControlsShown]: whether the viewer's own controls are shown (a tap hides or shows them).
 */
class HavenMediaViewerListener(
    val onPage: (Int) -> Unit,
    val onControlsShown: (Boolean) -> Unit,
)

val LocalHavenMediaViewerListener = staticCompositionLocalOf<HavenMediaViewerListener?> { null }
