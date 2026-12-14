/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.havenStateEventsRaw
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * Haven: a bridged post's counts on its own network (likes, reposts, replies, quotes, emoji reactions), from the hidden
 * `software.haven.post_counts` event its bridge sends about it (an `m.reference` to the post). Each field is null when
 * the network doesn't report it (unknown, not zero).
 */
data class ExternalCounts(
    val likes: Int? = null,
    val reposts: Int? = null,
    val replies: Int? = null,
    val quotes: Int? = null,
    val reactions: List<ExternalReaction> = emptyList(),
    /** The fields whose numbers already leave out everyone the Matrix side shows: those add up, the others don't. */
    val matrixExcluded: Set<String> = emptySet(),
    /** When the bridge sent these (its event's origin_server_ts): Matrix reactions after it aren't in them yet. */
    val sentAt: Long? = null,
)

/** One emoji reaction on the post's own network: a unicode emoji or a `:shortcode:`, with its image for a custom one. */
data class ExternalReaction(val key: String, val count: Int, val mxc: String? = null)

/** A post's counts as shown: the Matrix side's together with its network's ([ExternalCounts]). */
data class PostTotals(
    val likes: Int,
    val reposts: Int,
    val replies: Int,
    val quotes: Int,
    val reactions: List<ReactionSummary>,
)

object PostCountsEvents {
    const val TYPE = "software.haven.post_counts"

    /** The bridge state events naming their bridge bot (`bridgebot`): MSC2346's, and its older unstable type. */
    val BRIDGE_STATE_TYPES = listOf("m.bridge", "uk.half-shot.bridge")

    /** The post [event] (a post counts event) is about, its sender, when it was sent, and its counts; null if it isn't one. */
    fun parse(event: JSONObject): Parsed? {
        if (event.optString("type") != TYPE) return null
        val content = event.optJSONObject("content") ?: return null
        val relatesTo = content.optJSONObject("m.relates_to") ?: return null
        if (relatesTo.optString("rel_type") != "m.reference") return null
        val postId = relatesTo.optString("event_id").takeIf { it.isNotEmpty() } ?: return null
        val sender = event.optString("sender").takeIf { it.isNotEmpty() } ?: return null
        val reactions = content.optJSONArray("reactions")?.let { array ->
            (0 until array.length()).mapNotNull { i ->
                val reaction = array.optJSONObject(i) ?: return@mapNotNull null
                val key = reaction.optString("key").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val count = reaction.countOrNull("count")?.takeIf { it > 0 } ?: return@mapNotNull null
                ExternalReaction(key, count, reaction.optString("mxc").takeIf { it.startsWith("mxc://") })
            }
        }.orEmpty()
        val counts = ExternalCounts(
            likes = content.countOrNull("likes"),
            reposts = content.countOrNull("reposts"),
            replies = content.countOrNull("replies"),
            quotes = content.countOrNull("quotes"),
            reactions = reactions,
            matrixExcluded = content.optJSONArray("matrix_excluded").strings().toSet(),
            sentAt = event.optLong("origin_server_ts").takeIf { it > 0 },
        )
        return Parsed(postId, sender, event.optLong("origin_server_ts"), counts)
    }

    data class Parsed(val postId: String, val sender: String, val timestamp: Long, val counts: ExternalCounts)

    private fun JSONObject.countOrNull(name: String): Int? =
        if (has(name) && !isNull(name)) (opt(name) as? Number)?.toInt()?.takeIf { it >= 0 } else null

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }
}

/** Whether [key] is a like: 👍 in any skin tone, with or without a variation selector. */
fun isLikeKey(key: String): Boolean = withoutModifiers(key) == "👍"

/** [key] without variation selectors (U+FE0F) or skin tones (U+1F3FB-1F3FF), to match the same emoji however it's sent. */
private fun withoutModifiers(key: String): String = buildString {
    var i = 0
    while (i < key.length) {
        val cp = key.codePointAt(i)
        if (cp != 0xFE0F && cp !in 0x1F3FB..0x1F3FF) appendCodePoint(cp)
        i += Character.charCount(cp)
    }
}

/**
 * [post]'s counts with [external] (its network's) included. The Matrix side already shows some of the same people
 * (reactions bridged in, and the user's own sent out), so a field the bridge lists in `matrix_excluded` adds up; any other
 * takes the larger of the two, the network's with the Matrix reactions sent since the bridge counted (it hasn't seen
 * them yet: a like on a post with thousands would otherwise change nothing), as Haven Desktop does.
 *
 * [pendingLike] (liked or not) and [pendingRepost] are the user's ([me]) own like, unlike or repost still on their way,
 * shown already: counted until [post]'s reactions have caught up.
 */
fun totalsOf(
    post: FeedPost,
    external: ExternalCounts?,
    repostRecordSenders: Set<String> = emptySet(),
    quoteRecordSenders: Set<String> = emptySet(),
    me: String? = null,
    pendingLike: Boolean? = null,
    pendingRepost: Boolean = false,
): PostTotals {
    val sentAt = external?.sentAt
    fun combine(field: String, matrix: Int, network: Int?, newer: Int = 0): Int = when {
        network == null -> matrix
        field in (external?.matrixExcluded ?: emptySet()) -> matrix + network
        else -> maxOf(matrix, network + newer.coerceAtLeast(0))
    }
    fun newerSenders(summaries: List<ReactionSummary>): Set<String> =
        if (sentAt == null) emptySet() else summaries.flatMap { it.senders }.filter { it.timestamp > sentAt }.map { it.userId.value }.toSet()
    val likeReactions = post.reactions.filter { isLikeKey(it.key) }
    val likedInReactions = likeReactions.any { it.byMe }
    val likeChange = when {
        pendingLike == true && !likedInReactions -> 1
        pendingLike == false && likedInReactions -> -1
        else -> 0
    }
    val matrixLikes = (likeReactions.sumOf { it.count } + likeChange).coerceAtLeast(post.likeCount).coerceAtLeast(0)
    // An unlike on its way takes the user's own like away from the newer ones (an older one the network may have counted)
    val newerLikeSenders = newerSenders(likeReactions)
    val newerLikes = when (likeChange) {
        1 -> newerLikeSenders.size + 1
        -1 -> (newerLikeSenders - setOfNotNull(me)).size
        else -> newerLikeSenders.size
    }
    // Reposts: 🔁 reactions and plain MSC4501 reposts (a quote, with words of its own, isn't one), each person once (a
    // bridge's ghost often has both). A quote also puts a 🔁 on the post: a quoter's 🔁 counts as their quote only, as
    // on the networks.
    val repostReactions = post.reactions.filter { it.key == io.element.android.features.social.impl.msc.Msc4501.REPOST_KEY }
    val reactionReposters = repostReactions.flatMap { summary -> summary.senders.map { it.userId.value } }.toSet() - quoteRecordSenders
    // Without who reacted (an older cached post), only the reactions' count
    val sendersKnown = repostReactions.all { it.senders.size >= it.count }
    // A repost on its way: until its 🔁 is among the reactions (its record may be noted already)
    val repostPending = pendingRepost && repostReactions.none { it.byMe }
    val matrixReposts = ((reactionReposters + repostRecordSenders).size + if (repostPending && me !in repostRecordSenders) 1 else 0)
        .let { if (sendersKnown) it else it.coerceAtLeast(post.repostCount) }
    val newerReposts = (newerSenders(repostReactions) - quoteRecordSenders).size + if (repostPending) 1 else 0
    var reactions = post.reactions
    external?.reactions?.forEach { reaction ->
        // A custom emoji matches an image reaction (MSC4027, keyed by its mxc URL), else its :shortcode:
        val index = reactions.indexOfFirst { summary ->
            if (reaction.mxc != null) summary.key == reaction.mxc || summary.key == reaction.key else withoutModifiers(summary.key) == withoutModifiers(reaction.key)
        }
        reactions = if (index >= 0) {
            reactions.toMutableList().also { list ->
                list[index] = list[index].copy(count = combine("reactions", list[index].count, reaction.count, newerSenders(listOf(list[index])).size))
            }
        } else {
            reactions + ReactionSummary(key = reaction.mxc ?: reaction.key, count = reaction.count, byMe = false)
        }
    }
    return PostTotals(
        likes = combine("likes", matrixLikes, external?.likes, newerLikes),
        reposts = combine("reposts", matrixReposts, external?.reposts, newerReposts),
        replies = combine("replies", post.replyCount, external?.replies),
        quotes = external?.quotes ?: 0,
        reactions = reactions,
    )
}

/** [count] for a button: 4317 as 4.3K, 12500 as 12K, 1200000 as 1.2M. */
fun compactCount(count: Int): String = when {
    count < 1_000 -> count.toString()
    count < 10_000 -> trimmed(count / 1_000.0) + "K"
    count < 1_000_000 -> (count / 1_000).toString() + "K"
    count < 10_000_000 -> trimmed(count / 1_000_000.0) + "M"
    else -> (count / 1_000_000).toString() + "M"
}

private fun trimmed(value: Double): String {
    val tenths = (value * 10).toInt() / 10.0
    return if (tenths % 1.0 == 0.0) tenths.toInt().toString() else tenths.toString()
}

/**
 * Haven: bridged posts' counts on their own networks ([ExternalCounts]), as the bridges' post counts events come in with
 * the rest of a room's events (the feed's sync, room timelines, peeked pages): the newest per post. Only a room's own
 * bridge bot's are believed (the `bridgebot` of its bridge state): anyone in the room could send one.
 */
@SingleIn(SessionScope::class)
@Inject
class PostCountsStore(
    private val matrixClient: MatrixClient,
    private val httpApi: SocialHttpApi,
) {
    private class Entry(val sender: String, val timestamp: Long, val counts: ExternalCounts)

    private val entries = ConcurrentHashMap<Pair<RoomId, String>, Entry>()
    private val bridgeBots = ConcurrentHashMap<RoomId, Set<String>>()
    private val bridgeBotsLock = Mutex()
    private val fetched = ConcurrentHashMap.newKeySet<Pair<RoomId, String>>()

    private val _updates = MutableStateFlow(0)

    /** Changes whenever new counts come in. */
    val updates: StateFlow<Int> = _updates.asStateFlow()

    // Plain MSC4501 reposts and quotes seen, per post they repost: repost event id -> who reposted
    private val reposts = ConcurrentHashMap<Pair<RoomId, String>, ConcurrentHashMap<String, String>>()
    private val quotes = ConcurrentHashMap<Pair<RoomId, String>, ConcurrentHashMap<String, String>>()

    /** Notes the reposts and quotes among [posts] (wherever they are), counted with the posts they repost. */
    fun noteReposts(posts: List<FeedPost>) {
        var changed = false
        posts.forEach { post ->
            val relation = post.post.relation ?: return@forEach
            if (!post.post.isRepost) return@forEach
            val repostId = post.eventId?.value ?: return@forEach
            val target = runCatching { RoomId(relation.roomId) }.getOrNull() ?: return@forEach
            val records = if (post.post.isPlainRepost) reposts else quotes
            val senders = records.getOrPut(target to relation.eventId) { ConcurrentHashMap() }
            if (senders.put(repostId, post.sender.value) == null) changed = true
        }
        if (changed) _updates.update { it + 1 }
    }

    /** Who has plainly reposted [postId] in [roomId], as far as seen. */
    fun repostersOf(roomId: RoomId, postId: String): Set<String> = reposts[roomId to postId]?.values?.toSet().orEmpty()

    /** Who has quoted [postId] in [roomId], as far as seen. */
    fun quotersOf(roomId: RoomId, postId: String): Set<String> = quotes[roomId to postId]?.values?.toSet().orEmpty()

    /** Takes [event] if it's a post counts event (cheap for any other event). */
    fun accept(roomId: RoomId, event: JSONObject) {
        if (event.optString("type") != PostCountsEvents.TYPE) return
        val parsed = PostCountsEvents.parse(event) ?: return
        val key = roomId to parsed.postId
        val previous = entries[key]
        if (previous != null && previous.timestamp > parsed.timestamp) return
        entries[key] = Entry(parsed.sender, parsed.timestamp, parsed.counts)
        _updates.update { it + 1 }
    }

    /** [eventJson] (an event's raw JSON) if it's a post counts event. */
    fun acceptJson(roomId: RoomId, eventJson: String?) {
        if (eventJson == null || !eventJson.contains(PostCountsEvents.TYPE)) return
        runCatching { JSONObject(eventJson) }.getOrNull()?.let { accept(roomId, it) }
    }

    /** The counts of [postId] in [roomId] that its room's bridge sent; null when there are none (or not from the bridge). */
    suspend fun countsOf(roomId: RoomId, postId: String): ExternalCounts? {
        val entry = entries[roomId to postId] ?: return null
        return entry.counts.takeIf { entry.sender in bridgeBotsOf(roomId) }
    }

    /**
     * Looks up [postId]'s newest counts on the server, once: for a post shown without its room's timeline around it (e.g.
     * a thread opened from a link), where they may not have come in.
     */
    suspend fun fetch(roomId: RoomId, postId: String) {
        if (entries.containsKey(roomId to postId) || !fetched.add(roomId to postId)) return
        if (bridgeBotsOf(roomId).isEmpty()) return
        httpApi.relationsOfType(roomId.value, postId, "m.reference", PostCountsEvents.TYPE, limit = 1)
            .onFailure { Timber.tag(SocialRepository.LOG_TAG).d(it, "No post counts for %s", postId) }
            .getOrNull()
            ?.optJSONArray("chunk")
            ?.optJSONObject(0)
            ?.let { accept(roomId, it) }
    }

    private suspend fun bridgeBotsOf(roomId: RoomId): Set<String> {
        bridgeBots[roomId]?.let { return it }
        return bridgeBotsLock.withLock {
            bridgeBots[roomId]?.let { return@withLock it }
            val bots = readBridgeBots(roomId)
            // Only remembered once read: a room not synced yet is tried again next time
            bots?.also { bridgeBots[roomId] = it }.orEmpty()
        }
    }

    private suspend fun readBridgeBots(roomId: RoomId): Set<String>? {
        // Only rooms the SDK has (getRoom can wait indefinitely for any other)
        if (matrixClient.getRoomInfo(roomId).getOrNull() == null) return null
        val room = matrixClient.getRoom(roomId) ?: return null
        return room.use {
            PostCountsEvents.BRIDGE_STATE_TYPES.flatMap { type -> it.havenStateEventsRaw(type) }
                .mapNotNull { json -> runCatching { JSONObject(json).optJSONObject("content")?.optString("bridgebot") }.getOrNull() }
                .filter { it.startsWith("@") }
                .toSet()
        }
    }
}
