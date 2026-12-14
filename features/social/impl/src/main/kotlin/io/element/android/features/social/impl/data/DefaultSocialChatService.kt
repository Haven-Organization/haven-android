/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.SocialChatService
import io.element.android.features.social.api.SocialPostingMode
import io.element.android.features.social.api.SocialPostingState
import io.element.android.features.social.impl.msc.ChatCandidate
import io.element.android.features.social.impl.msc.Msc4501
import io.element.android.features.social.impl.msc.PostingRules
import io.element.android.features.social.impl.msc.SocialChat
import io.element.android.features.social.impl.msc.belongsInChat
import io.element.android.features.social.impl.msc.chatCandidateOf
import io.element.android.features.social.impl.msc.isChatMessage
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.BaseRoom
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.havenStateEventRaw
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.Timeline
import io.element.android.libraries.matrix.api.timeline.item.virtual.VirtualTimelineItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

/** Reads who may post in a room ([PostingRules]) from its local state. */
@SingleIn(SessionScope::class)
@Inject
class PostingRulesProvider(
    private val matrixClient: MatrixClient,
) {
    /** The rules of [room], read now. */
    suspend fun rulesOf(room: BaseRoom): PostingRules {
        val create = room.havenStateEventRaw("m.room.create", "")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val type = create?.optJSONObject("content")?.optString("type")?.takeIf { it.isNotEmpty() }
        if (!Msc4501.isSocialRoomType(type)) return NOT_SOCIAL
        val isProfile = Msc4501.isProfileRoomType(type)
        val powerLevels = room.havenStateEventRaw("m.room.power_levels", "")
            ?.let { runCatching { JSONObject(it).optJSONObject("content")?.toString() }.getOrNull() }
        val info = room.info()
        val creators = info.creators.map { it.value }.toSet()
        val owner = if (isProfile) {
            room.havenStateEventRaw(Msc4501.PROFILE_USER_ID, "")
                ?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.let { event -> (event.optJSONObject("content") ?: event).optString("user_id").takeIf { it.startsWith("@") } }
                ?: creators.firstOrNull()
                ?: create?.optString("sender")?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        return PostingRules(
            isSocial = true,
            isProfile = isProfile,
            owner = owner,
            powerLevelsJson = powerLevels,
            privilegedCreators = if (info.privilegedCreatorRole) creators else emptySet(),
            creators = creators,
        )
    }

    /** The rules of [room], as its state changes. */
    fun rulesFlow(room: BaseRoom): Flow<PostingRules> = room.roomInfoFlow
        .mapLatest { rulesOf(room) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** The rules of the room [roomId], as its state changes. */
    fun rulesFlow(roomId: RoomId): Flow<PostingRules> = matrixClient.getRoomInfoFlow(roomId)
        .conflate()
        .mapLatest {
            val room = matrixClient.getRoom(roomId) ?: return@mapLatest NOT_SOCIAL
            room.use { rulesOf(it) }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    companion object {
        val NOT_SOCIAL = PostingRules(isSocial = false, isProfile = false, owner = null, powerLevelsJson = null)
    }
}

/** A post's [ChatCandidate]. */
fun FeedPost.chatCandidate(): ChatCandidate? {
    val id = eventId?.value ?: return null
    return ChatCandidate(
        eventId = id,
        sender = sender.value,
        type = post.eventType,
        chatMarked = post.chatMarked,
        threadRootId = post.threadRootId,
        inReplyToId = post.inReplyToId,
    )
}

/** [posts] without a profile or group's chat messages, judged by [rules] (the Feed and the room's page show only posts). */
fun List<FeedPost>.withoutChat(rules: PostingRules?): List<FeedPost> {
    if (rules == null || !rules.isSocial) return this
    val byId = HashMap<String, ChatCandidate>(size)
    val candidates = map { post -> post.chatCandidate()?.also { byId[it.eventId] = it } }
    return filterIndexed { index, _ ->
        val candidate = candidates[index] ?: return@filterIndexed true
        !rules.isChatMessage(candidate, byId::get)
    }
}

/** A live timeline showing only a profile or group's chat, whose sends are marked as chat. */
private class SocialChatTimeline(
    private val inner: Timeline,
    private val rules: Flow<PostingRules>,
) : Timeline by inner {
    private val candidateCache = HashMap<Pair<String, Int?>, ChatCandidate?>()

    init {
        inner.setExtraSendContent(JSONObject().put(SocialChat.CHAT_KEY, true).toString())
    }

    override val timelineItems: Flow<List<MatrixTimelineItem>> = combine(inner.timelineItems, rules) { items, rules -> chatItems(items, rules) }
        .flowOn(Dispatchers.Default)

    /**
     * Older pages until one brings a chat message, or the room's start: a page of posts alone shows nothing new in the
     * chat, so the chat would be left at its loading indicator, paginating page by page through a long history of posts.
     */
    override suspend fun paginate(direction: Timeline.PaginationDirection): Result<Boolean> {
        if (direction != Timeline.PaginationDirection.BACKWARDS) return inner.paginate(direction)
        val before = chatEventCount()
        repeat(MAX_PAGES_WITHOUT_CHAT) {
            val result = inner.paginate(direction)
            val reachedStart = result.getOrElse { return result }
            if (reachedStart || chatEventCount() > before) return result
        }
        return Result.success(false)
    }

    private suspend fun chatEventCount(): Int = withContext(Dispatchers.Default) {
        chatItems(inner.timelineItems.first(), rules.first()).count { it is MatrixTimelineItem.Event }
    }

    private fun candidateOf(item: MatrixTimelineItem.Event): ChatCandidate? {
        val eventId = item.eventId?.value ?: return null
        val debugInfo = runCatching { item.event.timelineItemDebugInfoProvider() }
            .onFailure { Timber.w(it, "No event JSON for %s", eventId) }
            .getOrNull()
            ?: return null
        val json = debugInfo.originalJson ?: return null
        val editJson = debugInfo.latestEditedJson
        // Per edit too: its latest edit says whether it's marked as chat
        val key = eventId to editJson?.hashCode()
        synchronized(candidateCache) { if (key in candidateCache) return candidateCache[key] }
        val candidate = runCatching {
            chatCandidateOf(JSONObject(json), editJson?.let { runCatching { JSONObject(it) }.getOrNull() })
        }.getOrNull()
        synchronized(candidateCache) {
            if (candidateCache.size > 5000) candidateCache.clear()
            candidateCache[key] = candidate
        }
        return candidate
    }

    private fun chatItems(items: List<MatrixTimelineItem>, rules: PostingRules): List<MatrixTimelineItem> {
        if (!rules.isSocial) return items
        val byId = HashMap<String, ChatCandidate>()
        val candidates = items.map { item -> (item as? MatrixTimelineItem.Event)?.let { candidateOf(it)?.also { c -> byId[c.eventId] = c } } }
        val kept = items.filterIndexed { index, item ->
            when (item) {
                // Being sent (no event yet): from this chat, so chat
                is MatrixTimelineItem.Event -> candidates[index]?.let { rules.belongsInChat(it, byId::get) } ?: true
                else -> true
            }
        }
        // Day dividers left with nothing under them
        return kept.filterIndexed { index, item ->
            val isDivider = (item as? MatrixTimelineItem.Virtual)?.virtual is VirtualTimelineItem.DayDivider
            if (!isDivider) return@filterIndexed true
            val next = kept.getOrNull(index + 1)
            next is MatrixTimelineItem.Event
        }
    }
}

/** How many older pages [SocialChatTimeline.paginate] loads at most, at a time, looking for a chat message. */
private const val MAX_PAGES_WITHOUT_CHAT = 30

/** A room seen as its chat: see [SocialChatService.chatRoom]. */
private class SocialChatRoom(
    private val inner: JoinedRoom,
    rules: Flow<PostingRules>,
) : JoinedRoom by inner {
    override val liveTimeline: Timeline = SocialChatTimeline(inner.liveTimeline, rules)

    override suspend fun sendRaw(eventType: String, content: String): Result<String> {
        // Stickers (and anything else sent raw from the chat) are marked too, unless in a thread
        val marked = if (Msc4501.isFeedEventType(eventType)) {
            runCatching { SocialChat.withChatMarker(JSONObject(content)).toString() }.getOrDefault(content)
        } else {
            content
        }
        return inner.sendRaw(eventType, marked)
    }
}

@ContributesBinding(SessionScope::class)
@Inject
class DefaultSocialChatService(
    private val matrixClient: MatrixClient,
    private val rulesProvider: PostingRulesProvider,
) : SocialChatService {
    override fun chatRoom(room: JoinedRoom): JoinedRoom = SocialChatRoom(room, rulesProvider.rulesFlow(room))

    override fun postingState(roomId: RoomId): Flow<SocialPostingState?> = rulesProvider.rulesFlow(roomId).map { rules ->
        if (!rules.isSocial) return@map null
        SocialPostingState(
            isProfile = rules.isProfile,
            mode = rules.postingMode,
            rootPostLevel = rules.rootPostLevelForSettings(),
            usersDefault = rules.usersDefault,
        )
    }

    override suspend fun setPostingMode(roomId: RoomId, mode: SocialPostingMode): Result<Unit> =
        changePowerLevels(roomId) { SocialChat.withPostingMode(it, mode) }

    override suspend fun setRootPostLevel(roomId: RoomId, level: Int): Result<Unit> =
        changePowerLevels(roomId) { SocialChat.withRootPostLevel(it, level) }

    private suspend fun changePowerLevels(roomId: RoomId, change: (JSONObject) -> JSONObject): Result<Unit> {
        val room = matrixClient.getRoom(roomId) ?: return Result.failure(IllegalStateException("Room $roomId not found"))
        return room.use {
            runCatching {
                val current = it.havenStateEventRaw("m.room.power_levels", "")
                    ?.let { json -> JSONObject(json).optJSONObject("content") }
                    ?: JSONObject()
                it.sendRawState("m.room.power_levels", "", change(current).toString()).getOrThrow()
                Unit
            }
        }
    }
}
