/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.timeline

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Haven: the timeline's scroll position, kept by its room's (or thread's) node rather than by its view, which is dropped
 * while another screen is open over it: Back returns to the same spot.
 */
val LocalHavenTimelineListState = staticCompositionLocalOf<LazyListState?> { null }

@Composable
fun rememberHavenTimelineListState(): LazyListState {
    val fallback = rememberLazyListState()
    return LocalHavenTimelineListState.current ?: fallback
}
