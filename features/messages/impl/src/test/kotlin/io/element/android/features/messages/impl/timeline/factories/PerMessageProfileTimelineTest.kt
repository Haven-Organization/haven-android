/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.timeline.factories

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import io.element.android.features.messages.impl.fixtures.aTimelineItemsFactory
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.features.messages.impl.timeline.model.TimelineItemGroupPosition
import io.element.android.libraries.matrix.api.core.UniqueId
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.item.event.PerMessageProfile
import io.element.android.libraries.matrix.api.timeline.item.event.ProfileDetails
import io.element.android.libraries.matrix.api.timeline.item.event.withPerMessageProfile
import io.element.android.libraries.matrix.test.A_USER_ID
import io.element.android.libraries.matrix.test.timeline.aMessageContent
import io.element.android.libraries.matrix.test.timeline.anEventTimelineItem
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: messages sent with an MSC4144 per-message profile (a persona), shown like Haven Desktop shows them. */
@RunWith(RobolectricTestRunner::class)
class PerMessageProfileTimelineTest {
    private val sender = ProfileDetails.Ready(displayName = "Bridge", displayNameAmbiguous = false, avatarUrl = "mxc://s/bridge", displayedStatus = null)

    private fun persona(id: String = "alice", name: String? = "Alice", avatarUrl: String? = "mxc://s/alice", removed: Boolean = false) =
        PerMessageProfile(id = id, displayName = name, avatarUrl = avatarUrl, avatarRemoved = removed)

    @Test
    fun `a persona's name and avatar are shown, with the sender's ID beside the name`() {
        val shown = sender.withPerMessageProfile(persona()) as ProfileDetails.Ready
        assertThat(shown.displayName).isEqualTo("Alice")
        assertThat(shown.avatarUrl).isEqualTo("mxc://s/alice")
        // Shown like an ambiguous name, so it can't pass for someone else
        assertThat(shown.displayNameAmbiguous).isTrue()
    }

    @Test
    fun `what a persona doesn't set stays the sender's, and a removed avatar is none`() {
        assertThat(sender.withPerMessageProfile(null)).isEqualTo(sender)
        assertThat(sender.withPerMessageProfile(persona(name = null, avatarUrl = null))).isEqualTo(sender)
        assertThat(sender.withPerMessageProfile(persona(name = null, avatarUrl = null, removed = true))).isEqualTo(sender.copy(avatarUrl = null))
        assertThat((sender.withPerMessageProfile(persona(avatarUrl = null)) as ProfileDetails.Ready).avatarUrl).isEqualTo("mxc://s/bridge")
    }

    @Test
    fun `in the timeline, a persona's message shows the persona, and the sender's ID stays the real one`() = runTest {
        val event = timeline(listOf(persona())).single()
        assertThat(event.senderId).isEqualTo(A_USER_ID)
        assertThat((event.senderProfile as ProfileDetails.Ready).displayName).isEqualTo("Alice")
        assertThat(event.senderAvatar.url).isEqualTo("mxc://s/alice")
        // The avatar's colour comes from the persona
        assertThat(event.senderAvatar.id).isEqualTo("alice")
    }

    @Test
    fun `messages under different personas aren't grouped, under the same one they are`() = runTest {
        assertThat(timeline(listOf(persona("alice"), persona("bob"), null)).map { it.groupPosition })
            .containsExactly(TimelineItemGroupPosition.None, TimelineItemGroupPosition.None, TimelineItemGroupPosition.None).inOrder()
        assertThat(timeline(listOf(persona("alice"), persona("alice"))).map { it.groupPosition })
            .containsExactly(TimelineItemGroupPosition.First, TimelineItemGroupPosition.Last).inOrder()
    }

    /** The timeline's events for messages from one sender, a minute apart, each with its persona (or none). */
    private suspend fun TestScope.timeline(personas: List<PerMessageProfile?>): List<TimelineItem.Event> {
        val factory = aTimelineItemsFactory(config = TimelineItemsFactoryConfig(computeReadReceipts = false, computeReactions = false))
        val items = personas.mapIndexed { index, persona ->
            MatrixTimelineItem.Event(
                uniqueId = UniqueId("event-$index"),
                event = anEventTimelineItem(
                    sender = A_USER_ID,
                    senderProfile = sender,
                    timestamp = index * 60_000L,
                    content = aMessageContent(body = "Message $index").copy(perMessageProfile = persona),
                ),
            )
        }
        var events: List<TimelineItem.Event> = emptyList()
        factory.timelineItems.test {
            factory.replaceWith(timelineItems = items)
            events = awaitItem().filterIsInstance<TimelineItem.Event>().reversed()
            cancelAndIgnoreRemainingEvents()
        }
        return events
    }
}
