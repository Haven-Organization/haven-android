/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.haven

import chat.schildi.lib.preferences.ScPrefs
import chat.schildi.lib.preferences.ScPrefs.SwipeAction
import com.google.common.truth.Truth.assertThat
import io.element.android.features.messages.impl.actionlist.model.TimelineItemAction
import org.junit.Test

class HavenSwipeActionsTest {
    @Test
    fun `a swipe does the first of its menu actions the message has`() {
        val menu = listOf(TimelineItemAction.Forward, TimelineItemAction.EditCaption, TimelineItemAction.Unpin)
        assertThat(resolveSwipe(SwipeAction.EDIT, { menu }, canReact = true)).isEqualTo(HavenSwipe.Menu(TimelineItemAction.EditCaption))
        assertThat(resolveSwipe(SwipeAction.PIN, { menu }, canReact = true)).isEqualTo(HavenSwipe.Menu(TimelineItemAction.Unpin))
        assertThat(resolveSwipe(SwipeAction.FORWARD, { menu }, canReact = true)).isEqualTo(HavenSwipe.Menu(TimelineItemAction.Forward))
    }

    @Test
    fun `a swipe whose action the message's menu lacks does nothing`() {
        val menu = listOf(TimelineItemAction.Forward)
        assertThat(resolveSwipe(SwipeAction.REPLY, { menu }, canReact = true)).isNull()
        assertThat(resolveSwipe(SwipeAction.VIEW_SOURCE, { menu }, canReact = true)).isNull()
        assertThat(resolveSwipe(SwipeAction.NONE, { menu }, canReact = true)).isNull()
    }

    @Test
    fun `react opens the picker when the user can react`() {
        assertThat(resolveSwipe(SwipeAction.REACT, { emptyList() }, canReact = true)).isEqualTo(HavenSwipe.React)
        assertThat(resolveSwipe(SwipeAction.REACT, { emptyList() }, canReact = false)).isNull()
    }

    @Test
    fun `reply falls back to reply in thread, the only reply some menus have`() {
        val menu = listOf(TimelineItemAction.ReplyInThread)
        assertThat(resolveSwipe(SwipeAction.REPLY, { menu }, canReact = true)).isEqualTo(HavenSwipe.Menu(TimelineItemAction.ReplyInThread))
    }

    @Test
    fun `every setting but Nothing and React stands for some menu action, never Report content`() {
        for (key in SwipeAction.ALL) {
            val candidates = swipeCandidates(key)
            assertThat(candidates).doesNotContain(TimelineItemAction.ReportContent)
            if (key != SwipeAction.NONE && key != SwipeAction.REACT) assertThat(candidates).isNotEmpty()
        }
    }

    @Test
    fun `view source is used only while it's turned on, else the swipe's default`() {
        val left = ScPrefs.HAVEN_SWIPE_LEFT_ACTION.defaultValue
        val withViewSource = listOf(TimelineItemAction.Forward, TimelineItemAction.ViewSource)
        val withoutViewSource = listOf(TimelineItemAction.Forward)
        assertThat(resolveSwipeSetting(SwipeAction.VIEW_SOURCE, left, { withViewSource }, canReact = true))
            .isEqualTo(HavenSwipe.Menu(TimelineItemAction.ViewSource))
        assertThat(resolveSwipeSetting(SwipeAction.VIEW_SOURCE, left, { withoutViewSource }, canReact = true))
            .isEqualTo(HavenSwipe.Menu(TimelineItemAction.Forward))
        // Any other setting the message can't do does nothing, rather than the default
        assertThat(resolveSwipeSetting(SwipeAction.EDIT, left, { withoutViewSource }, canReact = true)).isNull()
    }
}
