/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import android.content.Context
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.ReceiptType
import io.element.android.features.social.impl.msc.SocialPostParser
import io.element.android.libraries.matrix.api.timeline.item.EventThreadInfo
import io.element.android.libraries.matrix.api.timeline.item.event.EventTimelineItem
import io.element.android.libraries.preferences.api.store.SessionPreferencesStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import timber.log.Timber

/**
 * Haven: how far the user has read a profile or group, for its page's tabs (their unread dots and jump to the first
 * unread post), like Haven Desktop. Posts are read up to the user's read receipt on the room's own timeline
 * ([mainReadTs]); replies, which Desktop's Posts tab leaves unread (its receipt is in the room's own thread only), up to
 * when the user last read the whole room here ([repliesReadTs]).
 */
data class SocialReadMarks(
    /** The time of the event the user's read receipt is on; null when that's not known (nothing then counts as unread). */
    val mainReadTs: Long?,
    val repliesReadTs: Long?,
) {
    /** Whether [post], someone else's, is unread. */
    fun isUnread(post: FeedPost): Boolean {
        if (post.isOwn) return false
        val readTs = (if (post.isThreadReply) repliesReadTs else mainReadTs) ?: return false
        return post.timestamp > readTs
    }
}

@SingleIn(SessionScope::class)
@Inject
class SocialReadState(
    @ApplicationContext context: Context,
    private val matrixClient: MatrixClient,
    private val timelineStore: SocialTimelineStore,
    private val http: SocialHttpApi,
    private val sessionPreferencesStore: SessionPreferencesStore,
) {
    private val preferences = context.getSharedPreferences("haven_social_replies_read", Context.MODE_PRIVATE)
    private val me get() = matrixClient.sessionId.value

    // Marked read here, shown at once rather than when the server's receipt comes back
    private val markedMain = MutableStateFlow<Map<RoomId, Long>>(emptyMap())
    private val markedReplies = MutableStateFlow<Map<RoomId, Long>>(emptyMap())

    private fun repliesKey(roomId: RoomId) = "$me|${roomId.value}"

    /** [roomId]'s read marks, as they change. */
    suspend fun marks(roomId: RoomId): Flow<SocialReadMarks> {
        val timeline = timelineStore.timeline(roomId) ?: return emptyFlow()
        val receiptTs = timeline.timelineItems.map { items ->
            val receiptId = timeline.latestUserReceiptEventId(me) ?: return@map null
            items.firstNotNullOfOrNull { item ->
                (item as? MatrixTimelineItem.Event)?.event?.takeIf { it.eventId?.value == receiptId }?.timestamp
            } ?: if (isRoomRead(roomId)) Long.MAX_VALUE else oldestTs(items)
        }.distinctUntilChanged()
        return combine(receiptTs, markedMain, markedReplies) { receipt, main, replies ->
            val mainTs = listOfNotNull(receipt, main[roomId]).maxOrNull()
            // Replies start as read as posts, the first time the room is seen
            val stored = preferences.getLong(repliesKey(roomId), -1L).takeIf { it >= 0 }
                ?: mainTs?.also { preferences.edit().putLong(repliesKey(roomId), it).apply() }
            SocialReadMarks(mainReadTs = mainTs, repliesReadTs = listOfNotNull(stored, replies[roomId]).maxOrNull())
        }.distinctUntilChanged()
    }

    /**
     * Marks [roomId]'s own timeline read, leaving its replies unread, like Haven Desktop's Posts and Media tabs: a read
     * receipt (public or private, as set) on its latest event outside threads, in the room's own thread, and the read
     * marker there. Haven: not on a cross-posted reply (a Replies tab one), so newer ones stay unread, like Haven web.
     */
    suspend fun markPostsRead(roomId: RoomId) {
        val timeline = timelineStore.timeline(roomId) ?: return
        val latest = timeline.timelineItems.first().asReversed().firstNotNullOfOrNull { item ->
            (item as? MatrixTimelineItem.Event)?.event?.takeIf {
                it.eventId != null && it.threadInfo() !is EventThreadInfo.ThreadResponse && !it.isCrossPostedReply()
            }
        } ?: return
        val eventId = latest.eventId?.value ?: return
        markedMain.update { it + (roomId to latest.timestamp) }
        val type = if (sessionPreferencesStore.isSendPublicReadReceiptsEnabled().first()) "m.read" else "m.read.private"
        timelineStore.joinedRoom(roomId)?.setUnreadFlag(isUnread = false)
        http.sendReceipt(roomId.value, eventId, type, threadId = "main")
            .onFailure { Timber.w(it, "Couldn't mark the posts of %s read", roomId) }
        http.setFullyRead(roomId.value, eventId)
    }

    /** Marks all of [roomId] read, replies included, like Haven Desktop's Posts & Replies tab (and the room list). */
    suspend fun markAllRead(roomId: RoomId) {
        val timeline = timelineStore.timeline(roomId) ?: return
        val newest = timeline.timelineItems.first().asReversed().firstNotNullOfOrNull { (it as? MatrixTimelineItem.Event)?.event?.timestamp }
            ?: System.currentTimeMillis()
        markedMain.update { it + (roomId to newest) }
        markedReplies.update { it + (roomId to newest) }
        preferences.edit().putLong(repliesKey(roomId), newest).apply()
        val type = if (sessionPreferencesStore.isSendPublicReadReceiptsEnabled().first()) ReceiptType.READ else ReceiptType.READ_PRIVATE
        timelineStore.joinedRoom(roomId)?.let { room ->
            room.setUnreadFlag(isUnread = false)
            room.markAsRead(type).onFailure { Timber.w(it, "Couldn't mark %s read", roomId) }
        }
    }

    private fun EventTimelineItem.isCrossPostedReply(): Boolean {
        val json = runCatching { timelineItemDebugInfoProvider().originalJson }.getOrNull() ?: return false
        return SocialPostParser.isCrossPostedReply(runCatching { JSONObject(json).optJSONObject("content") }.getOrNull())
    }

    private suspend fun isRoomRead(roomId: RoomId): Boolean {
        val info = timelineStore.joinedRoom(roomId)?.info() ?: return true
        return !info.isMarkedUnread && info.numUnreadMessages == 0L && info.numUnreadNotifications == 0L && info.numUnreadMentions == 0L
    }

    // The receipt is before what's loaded: all of it is newer
    private fun oldestTs(items: List<MatrixTimelineItem>): Long =
        items.firstNotNullOfOrNull { (it as? MatrixTimelineItem.Event)?.event?.timestamp }?.minus(1) ?: Long.MAX_VALUE
}
