/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.haven

import com.google.common.truth.Truth.assertThat
import io.element.android.features.messages.impl.aUserEventPermissions
import io.element.android.features.messages.impl.actionlist.ActionListEvent
import io.element.android.features.messages.impl.actionlist.ActionListState
import io.element.android.features.messages.impl.actionlist.createActionListPresenter
import io.element.android.features.messages.impl.actionlist.model.TimelineItemAction
import io.element.android.features.messages.impl.fixtures.aMessageEvent
import io.element.android.libraries.matrix.api.timeline.item.event.TimelineItemDebugInfoProvider
import io.element.android.libraries.matrix.test.timeline.aTimelineItemDebugInfo
import io.element.android.tests.testutils.test
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HavenExternalUrlTest {
    private fun urlOf(original: String?, edit: String? = null) =
        aTimelineItemDebugInfo(originalJson = original, latestEditedJson = edit).externalUrl()

    private fun message(url: String) = """{"type":"m.room.message","content":{"body":"a","external_url":$url}}"""

    @Test
    fun `it's the message's, or its edit's`() {
        val post = "https://bsky.app/profile/a.example/post/1"
        assertThat(urlOf(message("\"$post\""))).isEqualTo(post)
        val edit = """{"content":{"body":"* a","m.new_content":{"body":"a","external_url":"https://example.com/2"}}}"""
        assertThat(urlOf(message("\"$post\""), edit)).isEqualTo("https://example.com/2")
        // An edit that doesn't say
        assertThat(urlOf(message("\"$post\""), """{"content":{"m.new_content":{"body":"b"}}}""")).isEqualTo(post)
    }

    @Test
    fun `there's none without a web address`() {
        listOf("null", "1", "{}", "\"\"", "\"javascript:alert(1)\"", "\"intent://a#Intent;end\"", "\"file:///a\"").forEach {
            assertThat(urlOf(message(it))).isNull()
        }
        assertThat(urlOf(null)).isNull()
        assertThat(urlOf("not json")).isNull()
        assertThat(urlOf("""{"content":{"body":"a"}}""")).isNull()
    }

    @Test
    fun `a message whose source can't be read has none`() {
        val event = aMessageEvent(debugInfoProvider = TimelineItemDebugInfoProvider { error("closed") })
        assertThat(event.externalUrl).isNull()
    }

    @Test
    fun `a message with an external_url can be opened there`() = runTest {
        val presenter = createActionListPresenter(isDeveloperModeEnabled = false)
        presenter.test {
            val initialState = awaitItem()
            val json = """{"content":{"body":"a","external_url":"https://bsky.app/profile/a/post/1"}}"""
            initialState.eventSink.invoke(
                ActionListEvent.ComputeForMessage(
                    event = aMessageEvent(isMine = false, debugInfoProvider = { aTimelineItemDebugInfo(originalJson = json) }),
                    userEventPermissions = aUserEventPermissions(),
                )
            )
            val target = awaitItem().target as ActionListState.Target.Success
            assertThat(target.actions).containsAtLeast(TimelineItemAction.CopyLink, TimelineItemAction.OpenExternalUrl).inOrder()
        }
    }
}
