/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.impl.room

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.matrix.api.room.StateEventType
import io.element.android.libraries.matrix.api.room.join.JoinRule
import uniffi.matrix_sdk_ui.MembershipChangeFilter
import uniffi.matrix_sdk_ui.TimelineEventCondition
import uniffi.matrix_sdk_ui.TimelineEventFilter
import uniffi.ruma_events.TimelineEventType
import uniffi.ruma_events.timelineEventTypeFromString

/** Haven: webxdc game moves (Haven Desktop compatible), never shown as timeline rows. */
const val HAVEN_WEBXDC_UPDATE_EVENT_TYPE = "software.haven.webxdc.update"

/** Haven: bridges' counts of a bridged post on its own network, read by Social, never shown as timeline rows. */
const val HAVEN_POST_COUNTS_EVENT_TYPE = "software.haven.post_counts"

interface TimelineEventFilterFactory {
    fun create(
        hideMembershipInPublicChats: Boolean, // SC
        joinRule: JoinRule?,
        isEncrypted: Boolean?,
        excludedStateTypes: List<StateEventType>,
        // Haven: false for Social's own timelines, which read them (see HAVEN_POST_COUNTS_EVENT_TYPE)
        hidePostCounts: Boolean = true,
    ): TimelineEventFilter?
}

@ContributesBinding(AppScope::class)
class RustTimelineEventFilterFactory : TimelineEventFilterFactory {
    override fun create(
        hideMembershipInPublicChats: Boolean, // SC
        joinRule: JoinRule?,
        isEncrypted: Boolean?,
        excludedStateTypes: List<StateEventType>,
        hidePostCounts: Boolean,
    ): TimelineEventFilter? {
        val excludedEventTypes = excludedStateTypes.map { stateEventType ->
            TimelineEventCondition.EventType(TimelineEventType.fromState(stateEventType))
        }
        // If the room is publicly joinable and not encrypted, we also want to exclude membership changes and profile changes,
        // as they will pollute the timelines since they're quite common and not add much value.
        val excludedMembershipChanges = if (joinRule !is JoinRule.Invite && isEncrypted == false && hideMembershipInPublicChats) {
            listOf(
                TimelineEventCondition.MembershipChange(MembershipChangeFilter.JOIN),
                TimelineEventCondition.MembershipChange(MembershipChangeFilter.LEAVE),
                TimelineEventCondition.ProfileChange,
            )
        } else {
            emptyList()
        }

        // Exclude any custom state events not supported by the SDK
        val customStateEventsFilter = listOf(
            TimelineEventCondition.AnyCustomStateEvent,
            // Haven: hide webxdc game moves, which would otherwise show as unsupported events
            TimelineEventCondition.EventType(timelineEventTypeFromString(HAVEN_WEBXDC_UPDATE_EVENT_TYPE)),
        ) + listOfNotNull(
            // Haven: bridged posts' counts, which would otherwise show as unsupported events
            TimelineEventCondition.EventType(timelineEventTypeFromString(HAVEN_POST_COUNTS_EVENT_TYPE)).takeIf { hidePostCounts },
        )
        return if (excludedEventTypes.isNotEmpty() || excludedMembershipChanges.isNotEmpty()) {
            TimelineEventFilter.Exclude(customStateEventsFilter + excludedEventTypes + excludedMembershipChanges)
        } else {
            TimelineEventFilter.Exclude(customStateEventsFilter)
        }
    }
}
