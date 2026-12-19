/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.haven

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import chat.schildi.lib.preferences.ScPrefs.SwipeAction
import io.element.android.features.messages.impl.actionlist.model.TimelineItemAction
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.libraries.designsystem.icons.CompoundDrawables
import io.element.android.libraries.designsystem.theme.components.Icon

/** Haven: what a swipe on a message does, as set in Settings > Conversation screen. */
sealed interface HavenSwipe {
    val icon: Int

    /** Opens the reaction picker. */
    data object React : HavenSwipe {
        override val icon = CompoundDrawables.ic_compound_reaction
    }

    /** One of the actions of the message's long-press menu. */
    data class Menu(val action: TimelineItemAction) : HavenSwipe {
        override val icon = action.icon
    }
}

/** Haven: the swipe actions of the timeline's messages, given to its rows by the messages screen. */
class HavenSwipeHandler(
    /** What swiping [TimelineItem.Event] right (or left) does, or null when it does nothing for it. */
    val swipeFor: (event: TimelineItem.Event, right: Boolean) -> HavenSwipe?,
    val onSwipe: (event: TimelineItem.Event, swipe: HavenSwipe) -> Unit,
)

/** Haven: set by the messages screen; elsewhere (no handler) a swipe either way replies, as upstream. */
val LocalHavenSwipeHandler = compositionLocalOf<HavenSwipeHandler?> { null }

/**
 * Haven: what the swipe set to [key] does for a message whose long-press menu has [menuActions]: the first of the menu's
 * actions the setting stands for, or null when the menu has none of them (or the setting is Nothing).
 */
internal fun resolveSwipe(key: String, menuActions: () -> List<TimelineItemAction>, canReact: Boolean): HavenSwipe? {
    if (key == SwipeAction.REACT) return HavenSwipe.React.takeIf { canReact }
    val candidates = swipeCandidates(key)
    if (candidates.isEmpty()) return null
    val available = menuActions()
    return candidates.firstOrNull { it in available }?.let { HavenSwipe.Menu(it) }
}

/**
 * Haven: what the swipe set to [key] (with [defaultKey] its default) does, as [resolveSwipe]. View source is in the menu
 * only while it's turned on: a swipe set to it does the swipe's default meanwhile.
 */
internal fun resolveSwipeSetting(key: String, defaultKey: String, menuActions: () -> List<TimelineItemAction>, canReact: Boolean): HavenSwipe? =
    resolveSwipe(key, menuActions, canReact)
        ?: resolveSwipe(defaultKey, menuActions, canReact).takeIf { key == SwipeAction.VIEW_SOURCE }

/** The menu actions a swipe setting stands for, in order of preference. */
internal fun swipeCandidates(key: String): List<TimelineItemAction> = when (key) {
    SwipeAction.REPLY -> listOf(TimelineItemAction.Reply, TimelineItemAction.ReplyInThread)
    SwipeAction.REPLY_IN_THREAD -> listOf(TimelineItemAction.ReplyInThread)
    SwipeAction.FORWARD -> listOf(TimelineItemAction.Forward)
    SwipeAction.EDIT -> listOf(
        TimelineItemAction.Edit,
        TimelineItemAction.EditPoll,
        TimelineItemAction.EditCaption,
        TimelineItemAction.AddCaption,
    )
    SwipeAction.REMOVE_CAPTION -> listOf(TimelineItemAction.RemoveCaption)
    SwipeAction.END_POLL -> listOf(TimelineItemAction.EndPoll)
    SwipeAction.PIN -> listOf(TimelineItemAction.Pin, TimelineItemAction.Unpin)
    SwipeAction.COPY -> listOf(TimelineItemAction.CopyText, TimelineItemAction.CopyCaption)
    SwipeAction.COPY_LINK -> listOf(TimelineItemAction.CopyLink)
    SwipeAction.OPEN_EXTERNAL_URL -> listOf(TimelineItemAction.OpenExternalUrl)
    SwipeAction.VIEW_SOURCE -> listOf(TimelineItemAction.ViewSource)
    SwipeAction.REDACT -> listOf(TimelineItemAction.Redact)
    else -> emptyList()
}

/**
 * Haven: the icon of a swipe's action, coming in from the side the message moves away from: the start for a swipe right,
 * the end for a swipe left. Like [io.element.android.features.messages.impl.timeline.components.ReplySwipeIndicator].
 */
@Composable
internal fun RowScope.HavenSwipeIndicator(
    swipe: HavenSwipe,
    fromEnd: Boolean,
    swipeProgress: () -> Float,
    modifier: Modifier = Modifier,
) {
    Icon(
        modifier = modifier
            .align(Alignment.CenterVertically)
            .graphicsLayer {
                val distance = 36.dp.toPx() * swipeProgress().coerceAtMost(1f)
                translationX = if (fromEnd) -distance else distance
                alpha = swipeProgress()
            },
        painter = painterResource(swipe.icon),
        contentDescription = null,
    )
}
