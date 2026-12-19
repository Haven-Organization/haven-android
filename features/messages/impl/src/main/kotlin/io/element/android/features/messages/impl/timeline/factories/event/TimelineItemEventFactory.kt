/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.messages.impl.timeline.factories.event

import io.element.android.libraries.architecture.AsyncData
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import io.element.android.features.messages.impl.haven.HavenBridgePosts
import io.element.android.features.messages.impl.timeline.factories.TimelineItemsFactoryConfig
import io.element.android.features.messages.impl.timeline.groups.canBeDisplayedInBubbleBlock
import io.element.android.features.messages.impl.timeline.model.AggregatedReaction
import io.element.android.features.messages.impl.timeline.model.AggregatedReactionSender
import io.element.android.features.messages.impl.timeline.model.ReadReceiptData
import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.features.messages.impl.timeline.model.TimelineItemGroupPosition
import io.element.android.features.messages.impl.timeline.model.TimelineItemReactions
import io.element.android.features.messages.impl.timeline.model.TimelineItemReadReceipts
import io.element.android.features.messages.impl.timeline.model.TimelineItemThreadInfo
import io.element.android.features.messages.impl.utils.messagesummary.MessageSummaryFormatter
import io.element.android.libraries.core.bool.orTrue
import io.element.android.libraries.dateformatter.api.DateFormatter
import io.element.android.libraries.dateformatter.api.DateFormatterMode
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.permalink.PermalinkParser
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.item.EventThreadInfo
import io.element.android.libraries.matrix.api.timeline.item.ThreadSummary
import io.element.android.libraries.matrix.api.timeline.item.event.getAvatarUrl
import io.element.android.libraries.matrix.api.timeline.item.event.getDisambiguatedDisplayName
import io.element.android.libraries.matrix.api.timeline.item.event.MessageContent
import io.element.android.libraries.matrix.api.timeline.item.event.PerMessageProfile
import io.element.android.libraries.matrix.api.timeline.item.event.withPerMessageProfile
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.ui.messages.reply.map
import io.element.android.libraries.matrix.ui.model.powerLevelOf
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

private const val GROUPING_TIMEOUT_MS = 5 * 60 * 1000L

@AssistedInject
class TimelineItemEventFactory(
    @Assisted private val config: TimelineItemsFactoryConfig,
    private val contentFactory: TimelineItemContentFactory,
    private val matrixClient: MatrixClient,
    private val dateFormatter: DateFormatter,
    private val permalinkParser: PermalinkParser,
    private val summaryFormatter: MessageSummaryFormatter,
    private val room: JoinedRoom, // SC/Haven: sender power levels, now that upstream no longer passes room members here
    private val bridgePosts: HavenBridgePosts, // Haven: replies a bridge sent for the user
) {
    @AssistedFactory
    interface Creator {
        fun create(config: TimelineItemsFactoryConfig): TimelineItemEventFactory
    }

    suspend fun create(
        currentTimelineItem: MatrixTimelineItem.Event,
        index: Int,
        timelineItems: List<MatrixTimelineItem>,
    ): TimelineItem.Event {
        val currentSender = currentTimelineItem.event.sender
        val groupPosition =
            computeGroupPosition(currentTimelineItem, timelineItems, index)
        // Haven: an MSC4144 per-message profile's name and avatar are shown in place of the sender's, like Haven Desktop
        val perMessageProfile = currentTimelineItem.perMessageProfile()
        val senderProfile = currentTimelineItem.event.senderProfile.withPerMessageProfile(perMessageProfile)
        // Haven: a reply the room's bridge bot sent for the user is theirs
        val isBridgedOwn = bridgePosts.isBridgedOwn(room, currentTimelineItem.eventId, currentSender, perMessageProfile?.id)
        val sentTime = dateFormatter.format(
            timestamp = currentTimelineItem.event.timestamp,
            mode = DateFormatterMode.TimeOnly,
        )
        val sentDate = dateFormatter.format(
            timestamp = currentTimelineItem.event.timestamp,
            mode = DateFormatterMode.Day,
            useRelative = true,
        )
        val senderAvatarData = AvatarData(
            powerLevel = room.info().powerLevelOf(currentSender), // SC
            id = perMessageProfile?.takeIf { it.avatarUrl != null || it.avatarRemoved }?.id ?: currentSender.value,
            name = senderProfile.getDisambiguatedDisplayName(currentSender),
            url = senderProfile.getAvatarUrl(),
            size = AvatarSize.TimelineSender
        )
        val mappedThreadInfo = when (val threadInfo = currentTimelineItem.event.threadInfo()) {
            is EventThreadInfo.ThreadResponse -> {
                TimelineItemThreadInfo.ThreadResponse(threadInfo.threadRootId)
            }
            // Haven: a "thread" without replies isn't one. The SDK has a summary for an event once a thread timeline has
            // been opened on it (e.g. a post opened in Social, which shows its replies), even if none are ever sent
            is EventThreadInfo.ThreadRoot if threadInfo.summary.numberOfReplies <= 0 && threadInfo.summary.latestEvent !is AsyncData.Success -> null
            is EventThreadInfo.ThreadRoot -> {
                TimelineItemThreadInfo.ThreadRoot(
                    summary = threadInfo.summary.withHavenLatestSender(),
                    latestEventText = threadInfo.summary.latestEvent.dataOrNull()
                        ?.let {
                            contentFactory.create(
                                itemContent = it.content,
                                eventId = it.eventOrTransactionId.eventId,
                                isEditable = false,
                                sender = it.senderId,
                                senderProfile = it.senderProfile,
                            )
                        }
                        ?.let(summaryFormatter::format)
                )
            }
            null -> null
        }

        return TimelineItem.Event(
            id = currentTimelineItem.uniqueId,
            eventId = currentTimelineItem.eventId,
            transactionId = currentTimelineItem.transactionId,
            senderId = currentSender,
            senderProfile = senderProfile,
            senderAvatar = senderAvatarData,
            content = contentFactory.create(currentTimelineItem.event),
            isMine = currentTimelineItem.event.isOwn || isBridgedOwn,
            isEditable = currentTimelineItem.event.isEditable,
            canBeRepliedTo = currentTimelineItem.event.canBeRepliedTo,
            sentTimeMillis = currentTimelineItem.event.timestamp,
            sentTime = sentTime,
            sentDate = sentDate,
            groupPosition = groupPosition,
            reactionsState = currentTimelineItem.computeReactionsState(),
            readReceiptState = currentTimelineItem.computeReadReceiptState(),
            localSendState = currentTimelineItem.event.localSendState,
            editSendState = currentTimelineItem.event.editSendState,
            redactionSendState = currentTimelineItem.event.redactionSendState,
            inReplyTo = currentTimelineItem.event.inReplyTo()?.map(permalinkParser = permalinkParser),
            threadInfo = mappedThreadInfo,
            origin = currentTimelineItem.event.origin,
            timelineItemDebugInfoProvider = currentTimelineItem.event.timelineItemDebugInfoProvider,
            messageShieldProvider = currentTimelineItem.event.messageShieldProvider,
            sendHandleProvider = currentTimelineItem.event.sendHandleProvider,
            forwarder = currentTimelineItem.event.forwarder,
            forwarderProfile = currentTimelineItem.event.forwarderProfile,
            isBridgedOwn = isBridgedOwn,
        )
    }

    /**
     * Haven: the thread's latest reply shown with its per-message profile's name and avatar, and as the user when it's a
     * reply the room's bridge bot sent for them.
     */
    private suspend fun ThreadSummary.withHavenLatestSender(): ThreadSummary {
        val latest = (latestEvent as? AsyncData.Success)?.data ?: return this
        val profile = (latest.content as? MessageContent)?.perMessageProfile ?: return this
        val isBridgedOwn = bridgePosts.isBridgedOwn(room, latest.eventOrTransactionId.eventId, latest.senderId, profile.id)
        return copy(
            latestEvent = AsyncData.Success(
                latest.copy(
                    senderId = if (isBridgedOwn) matrixClient.sessionId else latest.senderId,
                    senderProfile = latest.senderProfile.withPerMessageProfile(profile),
                )
            )
        )
    }

    private fun MatrixTimelineItem.Event.computeReactionsState(): TimelineItemReactions {
        if (!config.computeReactions) {
            return TimelineItemReactions(reactions = persistentListOf())
        }
        var aggregatedReactions = this.event.reactions.map { reaction ->
            // Sort reactions within an aggregation by timestamp descending.
            // This puts the most recent at the top, useful in cases like the
            // reaction summary view or getting the most recent reaction.
            AggregatedReaction(
                key = reaction.key,
                currentUserId = matrixClient.sessionId,
                senders = reaction.senders
                    .sortedByDescending { it.timestamp }
                    .map {
                        AggregatedReactionSender(
                            senderId = it.senderId,
                            timestamp = it.timestamp,
                            sentTime = dateFormatter.format(
                                it.timestamp,
                                DateFormatterMode.TimeOrDate,
                            ),
                        )
                    }
                    .toImmutableList()
            )
        }
        // Sort aggregated reactions by count and then timestamp ascending, using
        // the most recent reaction in the aggregation(hence index 0).
        // This appends new aggregations on the end of the reaction layout.
        aggregatedReactions = aggregatedReactions
            .sortedWith(
                compareByDescending<AggregatedReaction> { it.count }
                    .thenBy { it.senders[0].timestamp }
            )
        return TimelineItemReactions(
            reactions = aggregatedReactions.toImmutableList()
        )
    }

    private fun MatrixTimelineItem.Event.computeReadReceiptState(): TimelineItemReadReceipts {
        if (!config.computeReadReceipts) {
            return TimelineItemReadReceipts(receipts = persistentListOf())
        }
        return TimelineItemReadReceipts(
            receipts = event.receipts
                .map { receipt ->
                    ReadReceiptData(
                        userId = receipt.userId,
                        formattedDate = dateFormatter.format(
                            receipt.timestamp,
                            mode = DateFormatterMode.TimeOrDate,
                        )
                    )
                }
                .toImmutableList()
        )
    }

    private fun MatrixTimelineItem.Event.perMessageProfile(): PerMessageProfile? = (event.content as? MessageContent)?.perMessageProfile

    private fun MatrixTimelineItem.Event.groupingSender(): Pair<UserId, String?> = event.sender to perMessageProfile()?.id

    private fun computeGroupPosition(
        currentTimelineItem: MatrixTimelineItem.Event,
        timelineItems: List<MatrixTimelineItem>,
        index: Int
    ): TimelineItemGroupPosition {
        val prevTimelineItem =
            timelineItems.getOrNull(index - 1) as? MatrixTimelineItem.Event
        val nextTimelineItem =
            timelineItems.getOrNull(index + 1) as? MatrixTimelineItem.Event
        // Haven: messages under different per-message profiles (MSC4144) aren't grouped, so each shows whose it is
        val currentSender = currentTimelineItem.groupingSender()
        val previousSender = prevTimelineItem?.groupingSender()
        val nextSender = nextTimelineItem?.groupingSender()

        val previousIsGroupable = prevTimelineItem?.let {
            it.canBeDisplayedInBubbleBlock() &&
                currentTimelineItem.event.timestamp - it.event.timestamp <= GROUPING_TIMEOUT_MS
        }.orTrue()
        val nextIsGroupable = nextTimelineItem?.let {
            it.canBeDisplayedInBubbleBlock() &&
                it.event.timestamp - currentTimelineItem.event.timestamp <= GROUPING_TIMEOUT_MS
        }.orTrue()

        return when {
            previousSender != currentSender && nextSender == currentSender -> {
                if (nextIsGroupable) {
                    TimelineItemGroupPosition.First
                } else {
                    TimelineItemGroupPosition.None
                }
            }
            previousSender == currentSender && nextSender == currentSender -> {
                if (previousIsGroupable) {
                    if (nextIsGroupable) {
                        TimelineItemGroupPosition.Middle
                    } else {
                        TimelineItemGroupPosition.Last
                    }
                } else {
                    if (nextIsGroupable) {
                        TimelineItemGroupPosition.First
                    } else {
                        TimelineItemGroupPosition.None
                    }
                }
            }
            // In the following case, we have nextSender != currentSender == true
            previousSender == currentSender -> {
                if (previousIsGroupable) {
                    TimelineItemGroupPosition.Last
                } else {
                    TimelineItemGroupPosition.None
                }
            }
            else -> TimelineItemGroupPosition.None
        }
    }
}
