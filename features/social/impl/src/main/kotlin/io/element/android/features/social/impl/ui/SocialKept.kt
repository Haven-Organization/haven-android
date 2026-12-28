/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Haven: what a Social screen keeps while another screen is open over it (media, a thread, a profile...): its lists'
 * scroll positions and what they showed. The screen's view is dropped meanwhile, and coming back to an empty list for
 * a moment would send it back to the top (and look like a refresh), so Back returns to the same spot. One per screen in
 * the back stack (see SocialFlowNode), gone with it.
 */
class SocialKept {
    internal val lists = HashMap<String, LazyListState>()
    internal val positions = HashMap<String, Pair<Int, Int>>()
    internal val values = HashMap<String, Any?>()
}

val LocalSocialKept = staticCompositionLocalOf<SocialKept?> { null }

/** A list state kept by this screen's [SocialKept] (else a saved one), restored to where it was once its items are back. */
@Composable
fun rememberKeptListState(key: String): LazyListState {
    val kept = LocalSocialKept.current
    val fallback = rememberLazyListState()
    val state = remember(kept, key) { kept?.lists?.getOrPut(key) { LazyListState() } ?: fallback }
    if (kept != null) {
        val target = remember(kept, key) { kept.positions[key] }
        DisposableEffect(kept, key, state) {
            onDispose { kept.positions[key] = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
        }
        // Back over a list that came back shorter for a moment (and so went to its top): back to where it was, once
        // its items are there again. Not when it's further down already (newer posts came in above).
        LaunchedEffect(kept, key, state) {
            val (index, offset) = target ?: return@LaunchedEffect
            if (index == 0 && offset == 0) return@LaunchedEffect
            withTimeoutOrNull(10_000) { snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > index } } ?: return@LaunchedEffect
            if (state.firstVisibleItemIndex < index && !state.isScrollInProgress) state.scrollToItem(index, offset)
        }
    }
    return state
}

/** The last [value] kept under [key] for this screen, to start from when it's shown again (else [default]). */
@Suppress("UNCHECKED_CAST")
@Composable
fun <T> keptOr(key: String, default: T): T {
    val kept = LocalSocialKept.current ?: return default
    return remember(kept, key) { kept.values[key] as T? } ?: default
}

/** Keeps [value] under [key] for this screen (see [keptOr]). */
@Composable
fun <T> Keep(key: String, value: T) {
    val kept = LocalSocialKept.current ?: return
    SideEffect { kept.values[key] = value }
}
