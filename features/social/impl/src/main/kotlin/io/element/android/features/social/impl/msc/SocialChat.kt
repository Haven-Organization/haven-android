/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import io.element.android.features.social.api.SocialPostingMode
import org.json.JSONObject

/**
 * Posts and chat in profile and group rooms, as in Haven Desktop's socialChat.ts.
 *
 * A profile or group room holds two timelines: its posts, shown on its page and in the Feed, and a chat. Haven decides
 * which a message belongs to, as no server enforces it:
 *
 * - Who may post at the top level is a power level, under a key in m.room.power_levels' `events` that's never sent as a
 *   real event ([ROOT_POST_LEVEL_KEY]), so servers never check it and replies work whatever event type they use. Without
 *   the key, a profile's owner posts along with anyone at their level (up to 100), such as the bridges that post for
 *   them, and a group's members all do. A profile's owner can always post, as a bridge may hold the room's top power
 *   level rather than them.
 * - A message marked [CHAT_KEY] is chat, so the people who may post can chat too. Only the chat's composer marks what
 *   it sends; anything sent from elsewhere, or forwarded, is judged like any other message.
 * - A message from someone who may not post is chat. A thread reply belongs wherever its thread's root does, and a
 *   plain reply to a chat message is chat.
 *
 * Everything is judged on the room's current state, so changing who may post re-sorts what's already there.
 */
object SocialChat {
    /** The power level needed to post at the top level of a profile or group's timeline. */
    const val ROOT_POST_LEVEL_KEY = "software.haven.social.root_post"

    /** Set to true on a message sent to a profile or group's chat rather than its timeline. */
    const val CHAT_KEY = "software.haven.social.chat"

    /** Who may post in a profile without a level of its own, at most: its admins. */
    const val PROFILE_ROOT_POST_LEVEL = 100

    /** Members start at this level in a room with a posting choice, so blocking someone is setting them to 0. */
    const val USERS_DEFAULT = 1

    /** The level of a member trusted to post where only trusted members may. */
    const val TRUSTED_LEVEL = 10

    /** How deep a chain of replies is followed to find whether it's chat. */
    const val MAX_REPLY_DEPTH = 5

    /** The power levels that make a posting choice, for a new room. */
    fun postingModeLevels(mode: SocialPostingMode): JSONObject = JSONObject()
        .put("users_default", USERS_DEFAULT)
        .put("events_default", if (mode == SocialPostingMode.Closed) TRUSTED_LEVEL else 0)
        .put("events", JSONObject().put(ROOT_POST_LEVEL_KEY, if (mode == SocialPostingMode.Anyone) USERS_DEFAULT else TRUSTED_LEVEL))

    /** A room's power levels content with a posting choice made, keeping everything else. */
    fun withPostingMode(content: JSONObject, mode: SocialPostingMode): JSONObject {
        val levels = postingModeLevels(mode)
        val result = JSONObject(content.toString())
        result.put("users_default", levels.getInt("users_default"))
        result.put("events_default", levels.getInt("events_default"))
        val events = result.optJSONObject("events") ?: JSONObject()
        events.put(ROOT_POST_LEVEL_KEY, levels.getJSONObject("events").getInt(ROOT_POST_LEVEL_KEY))
        result.put("events", events)
        return result
    }

    /** A room's power levels content with posting set to take [level] (Roles & Permissions), keeping everything else. */
    fun withRootPostLevel(content: JSONObject, level: Int): JSONObject {
        val result = JSONObject(content.toString())
        val events = result.optJSONObject("events") ?: JSONObject()
        events.put(ROOT_POST_LEVEL_KEY, level)
        result.put("events", events)
        return result
    }

    /** Whether a message's (wire) content is marked as chat. */
    fun isChatMarked(content: JSONObject?): Boolean = content?.opt(CHAT_KEY) == true

    /** [content] marked as chat, unless it's a thread reply: those belong wherever their thread's root does. */
    fun withChatMarker(content: JSONObject): JSONObject {
        val relation = content.optJSONObject("m.relates_to")
        if (relation?.optString("rel_type") == "m.thread") return content
        return content.put(CHAT_KEY, true)
    }
}

/** What decides who may post in a room: its kind, owner, creators and power levels. */
data class PostingRules(
    val isSocial: Boolean,
    val isProfile: Boolean,
    /** A profile's owner (its MSC4501 profile_user_id, else its creator). */
    val owner: String?,
    /** The room's m.room.power_levels content (JSON), or null when it has none. */
    val powerLevelsJson: String?,
    /** Room version 12 creators, above any power level. */
    val privilegedCreators: Set<String> = emptySet(),
    /** Creators, who have 100 in a room without power levels (before room version 12). */
    val creators: Set<String> = emptySet(),
) {
    /** The room's m.room.power_levels content, or null when it has none. */
    val powerLevels: JSONObject? by lazy { powerLevelsJson?.let { runCatching { JSONObject(it) }.getOrNull() } }

    val usersDefault: Int get() = powerLevels?.safeInt("users_default") ?: 0
    private val eventsDefault: Int get() = powerLevels?.safeInt("events_default") ?: 0
    private val rootPostKeyLevel: Int? get() = powerLevels?.optJSONObject("events")?.safeInt(SocialChat.ROOT_POST_LEVEL_KEY)

    /** Whether the room says who may post, rather than leaving it to the default. */
    val hasRootPostLevel: Boolean get() = rootPostKeyLevel != null

    /** A user's power level in the room ([Double.POSITIVE_INFINITY] for a room version 12 creator). */
    fun userPowerLevel(userId: String): Double {
        if (userId in privilegedCreators) return Double.POSITIVE_INFINITY
        val levels = powerLevels ?: return if (userId in creators) 100.0 else 0.0
        return (levels.optJSONObject("users")?.safeInt(userId) ?: levels.safeInt("users_default") ?: 0).toDouble()
    }

    /** The power level needed to post at the top level: the room's own, or the default for its kind. */
    fun requiredRootPostLevel(): Double {
        rootPostKeyLevel?.let { return it.toDouble() }
        if (!isProfile) return Double.NEGATIVE_INFINITY
        // The owner's level, so the bridges that post for them (which share it) post too. Never below the level members
        // start at, which would let everyone post.
        val ownerLevel = owner?.let { userPowerLevel(it) } ?: SocialChat.PROFILE_ROOT_POST_LEVEL.toDouble()
        return if (ownerLevel > usersDefault) minOf(ownerLevel, SocialChat.PROFILE_ROOT_POST_LEVEL.toDouble()) else SocialChat.PROFILE_ROOT_POST_LEVEL.toDouble()
    }

    /** Whether [userId] may post at the top level of the room's timeline. */
    fun canPostAtRoot(userId: String): Boolean {
        if (!isSocial) return true
        if (isProfile && owner == userId) return true
        return userPowerLevel(userId) >= requiredRootPostLevel()
    }

    /**
     * The room's posting choice, read from its power levels. Null when the room hasn't made one (no
     * [SocialChat.ROOT_POST_LEVEL_KEY]), unless members can't send at all, which servers enforce anyway.
     */
    val postingMode: SocialPostingMode?
        get() {
            if (eventsDefault > usersDefault) return SocialPostingMode.Closed
            if (!hasRootPostLevel) return null
            return if (requiredRootPostLevel() > usersDefault) SocialPostingMode.Trusted else SocialPostingMode.Anyone
        }

    /** The posting choice closest to how the room behaves, made or not. */
    val effectivePostingMode: SocialPostingMode
        get() = postingMode ?: if (requiredRootPostLevel() > usersDefault) SocialPostingMode.Trusted else SocialPostingMode.Anyone

    /** The level that posting takes, to show and edit in Roles & Permissions: the room's own, or what it behaves as without one. */
    fun rootPostLevelForSettings(): Int {
        val level = requiredRootPostLevel()
        return if (level.isFinite()) level.toInt() else usersDefault
    }

    private fun JSONObject.safeInt(key: String): Int? {
        val value = opt(key) as? Number ?: return null
        val asDouble = value.toDouble()
        if (asDouble != Math.floor(asDouble) || Math.abs(asDouble) > 9007199254740991.0) return null
        return asDouble.toInt()
    }
}

/** A message, as much of it as deciding post or chat needs. */
data class ChatCandidate(
    val eventId: String,
    val sender: String,
    /** The event type: only message-like events can be posts or chat. */
    val type: String,
    /** Whether its (wire) content has [SocialChat.CHAT_KEY]. */
    val chatMarked: Boolean,
    /** The root of the `m.thread` it's in, if any (from the wire content: an edit's new content has no relation). */
    val threadRootId: String?,
    /** Its direct parent (`m.in_reply_to`), if any. */
    val inReplyToId: String?,
)

/**
 * Whether [event] belongs to a profile or group's chat rather than its timeline. False for anything that isn't a
 * message (state, reactions, edits) and in any room that isn't one. [find] looks up other loaded messages of the room.
 */
fun PostingRules.isChatMessage(event: ChatCandidate, find: (String) -> ChatCandidate?, depth: Int = 0): Boolean {
    if (!isSocial || !Msc4501.isFeedEventType(event.type)) return false

    // A thread reply belongs wherever its root does. One whose root can't be found is left with the posts.
    event.threadRootId?.let { rootId ->
        val root = find(rootId)
        return root != null && depth < SocialChat.MAX_REPLY_DEPTH && isChatMessage(root, find, depth + 1)
    }

    if (event.chatMarked) return true
    if (!canPostAtRoot(event.sender)) return true

    // A plain reply to a chat message, e.g. from a client that doesn't mark chat, is chat too.
    val repliedTo = event.inReplyToId
    if (repliedTo != null && depth < SocialChat.MAX_REPLY_DEPTH) {
        val original = find(repliedTo)
        if (original != null && isChatMessage(original, find, depth + 1)) return true
    }
    return false
}

/** Whether an event belongs in a profile or group's chat: anything that isn't a post or a reply to one. */
fun PostingRules.belongsInChat(event: ChatCandidate?, find: (String) -> ChatCandidate?): Boolean {
    if (!isSocial) return true
    if (event == null || !Msc4501.isFeedEventType(event.type)) return true
    return isChatMessage(event, find)
}

/**
 * A message's [ChatCandidate] from its raw event JSON, or null if it has no id or sender. Whether it's marked as chat is
 * read from [latestEdit] (the raw JSON of its latest `m.replace` edit), when its sender made it: an edit can move a
 * message between the chat and the posts. Its relations are always the original's (an edit's content has none).
 */
fun chatCandidateOf(event: JSONObject, latestEdit: JSONObject? = null): ChatCandidate? {
    val eventId = event.optString("event_id").takeIf { it.isNotEmpty() } ?: return null
    val sender = event.optString("sender").takeIf { it.isNotEmpty() } ?: return null
    val content = event.optJSONObject("content")
    val relatesTo = content?.optJSONObject("m.relates_to")
    val editedContent = latestEdit
        ?.takeIf { edit -> edit.optString("sender").let { it.isEmpty() || it == sender } }
        ?.optJSONObject("content")
        ?.optJSONObject("m.new_content")
    return ChatCandidate(
        eventId = eventId,
        sender = sender,
        type = event.optString("type"),
        chatMarked = SocialChat.isChatMarked(editedContent ?: content),
        threadRootId = relatesTo?.takeIf { it.optString("rel_type") == "m.thread" }?.optString("event_id")?.takeIf { it.isNotEmpty() },
        inReplyToId = relatesTo?.optJSONObject("m.in_reply_to")?.optString("event_id")?.takeIf { it.isNotEmpty() },
    )
}
