/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import io.element.android.features.social.impl.data.SocialHttpException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.social.impl.R
import io.element.android.features.social.impl.SocialDeps
import io.element.android.features.social.impl.SocialNavigator
import io.element.android.features.social.impl.data.FeedPost
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.core.ThreadId
import io.element.android.libraries.matrix.api.room.CreateTimelineParams
import io.element.android.libraries.matrix.api.timeline.Timeline
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private sealed interface ThreadState {
    data object Loading : ThreadState
    /** Not following its room, and it can't be read without: [isPrivate] if the server says it's for members only. */
    data class NotJoined(val isPrivate: Boolean) : ThreadState
    data class Loaded(val posts: List<FeedPost>) : ThreadState
}

/** A post and its replies (`m.thread`), with the opened post highlighted. */
@Composable
fun SocialThreadScreen(
    deps: SocialDeps,
    navigator: SocialNavigator,
    roomId: RoomId,
    eventId: String,
    modifier: Modifier = Modifier,
    via: List<String> = emptyList(),
) {
    val interactions = rememberPostInteractionState()
    val callbacks = rememberPostCallbacks(deps, navigator, interactions)
    val openedTimelines = remember { mutableListOf<Timeline>() }
    DisposableEffect(Unit) {
        onDispose { openedTimelines.forEach { runCatching { it.close() } } }
    }
    // Opened from a feed or list: that post is already known, so it shows at once while its thread loads.
    val known = remember(roomId, eventId) { deps.timelineStore.openedPost(roomId, eventId) }
    // Haven: or what it showed before another screen was opened over it (see SocialKept)
    val initial = keptOr<ThreadState?>("thread:$roomId:$eventId", null)
        ?: if (known != null) ThreadState.Loaded(listOf(known)) else ThreadState.Loading
    val state by produceState(initial, roomId, eventId) {
        val room = deps.timelineStore.joinedRoom(roomId) ?: run {
            // Not following this room: peek, like Haven Desktop (works for world-readable profiles and groups).
            val focused = deps.peek.post(roomId, eventId)
            val focusedPost = focused.getOrNull()
            val thread = focusedPost?.let { deps.peek.thread(roomId, it.post.threadRootId ?: eventId) }
            val peeked = thread?.getOrNull()
            // Refused (rather than not found): the room isn't world-readable
            val isPrivate = listOfNotNull(focused.exceptionOrNull(), thread?.exceptionOrNull())
                .any { it is SocialHttpException && it.statusCode == 403 }
            value = if (peeked != null) ThreadState.Loaded(peeked) else ThreadState.NotJoined(isPrivate)
            // Then live once the room is joined (a follow, or just joined and not ready yet), so new replies show.
            awaitJoinedRoom(deps, roomId)
        }
        // Find the thread root: the opened post may itself be a reply. Known already when opened from a list.
        val knownRootId = known?.let { it.post.threadRootId ?: eventId }
        val focused = if (knownRootId != null) null else room.createTimeline(CreateTimelineParams.Focused(EventId(eventId))).getOrNull()
        val focusedPosts = focused?.let { timeline ->
            openedTimelines += timeline
            withTimeoutOrNull(15.seconds) {
                deps.timelineStore.postsOf(roomId, timeline).first { list -> list.any { it.eventId?.value == eventId } }
            }
        }.orEmpty()
        val rootId = focusedPosts.firstOrNull { it.eventId?.value == eventId }?.post?.threadRootId ?: knownRootId ?: eventId
        // Posts shown even if the thread's timeline doesn't have them (yet): the one opened from a list, and the thread
        // root, which a threaded timeline doesn't always include (it may only hold the replies). The thread's own copy
        // replaces either once it's there.
        val extra = MutableStateFlow(listOfNotNull(known) + focusedPosts.filter { it.eventId?.value == eventId || it.eventId?.value == rootId })
        launch {
            if (extra.value.any { it.eventId?.value == rootId }) return@launch
            val root = deps.timelineStore.feedPost(roomId, rootId)
                ?: deps.peek.post(roomId, rootId).getOrNull()?.copy(peeked = false)
                ?: return@launch
            extra.update { current -> if (current.any { it.eventId == root.eventId }) current else current + root }
        }
        // The thread's replies from the server too: the SDK's threaded timeline sometimes comes back without them (e.g.
        // a thread it has no summary for). Encrypted replies can't be read this way and are left to the timeline.
        launch {
            val fromServer = deps.peek.thread(roomId, rootId).getOrNull() ?: return@launch
            extra.update { current ->
                current + fromServer.filter { p -> current.none { it.eventId == p.eventId } }.map { it.copy(peeked = false) }
            }
        }
        val thread = room.createTimeline(CreateTimelineParams.Threaded(ThreadId(rootId))).getOrNull()
        if (thread == null) {
            extra.collect { posts -> value = ThreadState.Loaded(posts.distinctBy { it.listKey }.sortedBy { it.timestamp }) }
            return@produceState
        }
        openedTimelines += thread
        // Show the thread as it loads, rather than after the first page.
        launch {
            thread.paginate(Timeline.PaginationDirection.BACKWARDS)
            // Nothing at all after loading: the post isn't available.
            if (value == ThreadState.Loading) value = ThreadState.Loaded(emptyList())
        }
        combine(deps.timelineStore.postsOf(roomId, thread), extra) { list, extras ->
            list + extras.filter { e -> list.none { it.eventId == e.eventId } }.distinctBy { it.listKey }
        }.collect { posts ->
            if (posts.isEmpty()) return@collect
            // Oldest first, like a conversation.
            value = ThreadState.Loaded(posts.sortedBy { it.timestamp })
        }
    }
    Keep("thread:$roomId:$eventId", state)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                titleStr = stringResource(R.string.social_post_title),
                navigationIcon = { BackButton(onClick = navigator::back) },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                ThreadState.Loading -> SocialSpinner(Modifier.align(Alignment.Center))
                is ThreadState.NotJoined -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyStateInline(stringResource(if (s.isPrivate) R.string.social_post_on_private_profile else R.string.social_follow_to_see_post))
                        Button(text = stringResource(R.string.social_follow), onClick = { navigator.openFollow(roomId, eventId, via) })
                    }
                }
                is ThreadState.Loaded -> if (s.posts.isEmpty()) {
                    EmptyStateInline(stringResource(R.string.social_post_unavailable))
                } else {
                    val ordered = remember(s.posts) { threadOrder(s.posts) }
                    LazyColumn(Modifier.fillMaxSize(), state = rememberKeptListState("thread")) {
                        itemsIndexed(ordered, key = { _, it -> it.post.listKey }) { index, item ->
                            val post = item.post
                            val isFocused = post.eventId?.value == eventId
                            PostTile(
                                post = post,
                                deps = deps,
                                callbacks = callbacks,
                                focused = isFocused,
                                showReplyHeader = false,
                                connectAbove = item.connectedToAbove,
                                connectBelow = ordered.getOrNull(index + 1)?.connectedToAbove == true,
                                modifier = if (isFocused) Modifier.background(ElementTheme.colors.bgSubtleSecondary) else Modifier,
                            )
                        }
                    }
                }
            }
        }
    }
    PostInteractionOverlays(deps, interactions)
}

/**
 * Waits until the user is in the room and the SDK has it ready (just after a join it can take a moment to appear in the
 * room list).
 */
private suspend fun awaitJoinedRoom(deps: SocialDeps, roomId: RoomId): JoinedRoom {
    deps.matrixClient.getRoomInfoFlow(roomId).first { it.orElse(null)?.currentUserMembership == CurrentUserMembership.JOINED }
    while (true) {
        deps.timelineStore.joinedRoom(roomId)?.let { return it }
        delay(500.milliseconds)
    }
}

/** A post in a thread, in thread order, and whether a line joins it to the post above it (the one it replies to). */
private class ThreadItem(val post: FeedPost, val connectedToAbove: Boolean)

/**
 * A thread's posts in conversation order, like Haven Desktop's thread view: the root, then each reply (oldest first)
 * followed by the replies to it. A reply to a reply comes right under the reply it answers, joined to it by a line; the
 * root's direct replies aren't joined to it (they're the thread's replies, each starting its own conversation).
 * A post's parent is the post it names in `m.in_reply_to`, else its thread's root.
 */
private fun threadOrder(posts: List<FeedPost>): List<ThreadItem> {
    val byId = posts.mapNotNull { p -> p.eventId?.value?.let { it to p } }.toMap()
    fun parentOf(p: FeedPost): String? = (p.post.inReplyToId ?: p.post.threadRootId)
        ?.takeIf { it != p.eventId?.value && it in byId }
    val children = posts.groupBy { parentOf(it) }
    val result = ArrayList<ThreadItem>(posts.size)
    val placed = HashSet<String>()
    fun place(post: FeedPost, connected: Boolean) {
        if (!placed.add(post.listKey)) return
        result += ThreadItem(post, connected)
        val isRoot = parentOf(post) == null
        children[post.eventId?.value].orEmpty().sortedBy { it.timestamp }.forEachIndexed { i, child ->
            // Only the first reply comes straight under it; the next comes after that one's own replies.
            place(child, connected = !isRoot && i == 0)
        }
    }
    // Posts with no loaded parent start the list (normally just the root), oldest first.
    children[null].orEmpty().sortedBy { it.timestamp }.forEach { place(it, connected = false) }
    // Anything left (a reply cycle): oldest first, unconnected.
    posts.sortedBy { it.timestamp }.forEach { place(it, connected = false) }
    return result
}
