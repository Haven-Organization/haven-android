/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.api.SocialPostingMode
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven Desktop's socialChat.test.ts, for the same rules here. */
@RunWith(RobolectricTestRunner::class)
class SocialChatTest {
    private val owner = "@owner:example.org"
    private val fan = "@fan:example.org"
    private val mod = "@mod:example.org"
    private val bridge = "@bridge:example.org"

    private fun rules(kind: String, levels: JSONObject?, roomVersion12: Boolean = false) = PostingRules(
        isSocial = true,
        isProfile = kind == "profile",
        owner = if (kind == "profile") owner else null,
        powerLevelsJson = levels?.toString(),
        privilegedCreators = if (roomVersion12) setOf(owner) else emptySet(),
        creators = setOf(owner),
    )

    private fun users(vararg pairs: Pair<String, Int>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }
    private fun levels(vararg pairs: Pair<String, Any>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }
    private fun rootPost(level: Int) = JSONObject().put(SocialChat.ROOT_POST_LEVEL_KEY, level)
    private fun withMode(mode: SocialPostingMode, vararg pairs: Pair<String, Any>) = SocialChat.withPostingMode(levels(*pairs), mode)

    private var nextId = 0
    private fun message(
        sender: String,
        type: String = "m.room.message",
        chatMarked: Boolean = false,
        threadRootId: String? = null,
        inReplyToId: String? = null,
    ) = ChatCandidate("$" + (++nextId), sender, type, chatMarked, threadRootId, inReplyToId)

    private fun PostingRules.isChat(event: ChatCandidate, vararg loaded: ChatCandidate) =
        isChatMessage(event, loaded.associateBy { it.eventId }::get)

    // Who may post

    @Test
    fun `lets only a profile's owner post when the room doesn't say`() {
        val room = rules("profile", levels("users" to users(owner to 100)))
        assertThat(room.requiredRootPostLevel()).isEqualTo(100.0)
        assertThat(room.canPostAtRoot(owner)).isTrue()
        assertThat(room.canPostAtRoot(fan)).isFalse()
    }

    @Test
    fun `lets a profile's owner post even below the level, as a bridge may hold it`() {
        assertThat(rules("profile", levels("users" to users(bridge to 100))).canPostAtRoot(owner)).isTrue()
    }

    @Test
    fun `lets the bridges that post for a profile's owner post, at the owner's level`() {
        val room = rules("profile", levels("users" to users(owner to 99, mod to 99, fan to 50)))
        assertThat(room.requiredRootPostLevel()).isEqualTo(99.0)
        assertThat(room.canPostAtRoot(mod)).isTrue()
        assertThat(room.canPostAtRoot(fan)).isFalse()
    }

    @Test
    fun `keeps a profile owner-only when the owner is at the level everyone starts at`() {
        val room = rules("profile", levels("users" to users(bridge to 100)))
        assertThat(room.requiredRootPostLevel()).isEqualTo(100.0)
        assertThat(room.canPostAtRoot(fan)).isFalse()
    }

    @Test
    fun `lets everyone in a group post when the room doesn't say`() {
        assertThat(rules("group", levels()).canPostAtRoot(fan)).isTrue()
    }

    @Test
    fun `follows the room's own level, and a member set below it can't post`() {
        val room = rules("group", levels("users_default" to 1, "users" to users(owner to 100, fan to 0), "events" to rootPost(1)))
        assertThat(room.canPostAtRoot(mod)).isTrue()
        assertThat(room.canPostAtRoot(fan)).isFalse()
    }

    @Test
    fun `lets a profile's added posters post`() {
        val room = rules("profile", levels("users" to users(owner to 100, mod to 50), "events" to rootPost(50)))
        assertThat(room.canPostAtRoot(mod)).isTrue()
        assertThat(room.canPostAtRoot(fan)).isFalse()
    }

    @Test
    fun `counts a room version 12 creator as above every level`() {
        assertThat(rules("group", levels("events" to rootPost(1000)), roomVersion12 = true).canPostAtRoot(owner)).isTrue()
    }

    @Test
    fun `posts in a room that isn't a profile or group are never chat`() {
        val room = PostingRules(isSocial = false, isProfile = false, owner = null, powerLevelsJson = null)
        assertThat(room.canPostAtRoot(fan)).isTrue()
        assertThat(room.isChat(message(fan, chatMarked = true))).isFalse()
    }

    // What's chat

    @Test
    fun `puts a message from someone who can't post in the chat`() {
        val room = rules("profile", levels("users" to users(owner to 100)))
        assertThat(room.isChat(message(fan))).isTrue()
        assertThat(room.isChat(message(fan, type = Msc4501.EVENT_POST))).isTrue()
        assertThat(room.isChat(message(owner))).isFalse()
    }

    @Test
    fun `puts a marked message in the chat, even from the owner`() {
        val room = rules("profile", levels("users" to users(owner to 100)))
        assertThat(room.isChat(message(owner, chatMarked = true))).isTrue()
    }

    @Test
    fun `keeps a thread reply with its root`() {
        val room = rules("profile", levels("users" to users(owner to 100)))
        val post = message(owner)
        val chat = message(owner, chatMarked = true)
        // A fan's reply to a post is a reply to the post, not chat.
        assertThat(room.isChat(message(fan, threadRootId = post.eventId), post, chat)).isFalse()
        assertThat(room.isChat(message(owner, threadRootId = chat.eventId), post, chat)).isTrue()
        // A root that isn't loaded is left with the posts.
        assertThat(room.isChat(message(fan, threadRootId = "\$unknown"), post, chat)).isFalse()
    }

    @Test
    fun `puts a plain reply to a chat message in the chat`() {
        val room = rules("profile", levels("users" to users(owner to 100)))
        val chat = message(fan)
        assertThat(room.isChat(message(owner, inReplyToId = chat.eventId), chat)).isTrue()
    }

    @Test
    fun `leaves what isn't a message in the chat, and posts out of it`() {
        val room = rules("profile", levels("users" to users(owner to 100)))
        assertThat(room.belongsInChat(message(fan, type = "m.room.member")) { null }).isTrue()
        assertThat(room.belongsInChat(null) { null }).isTrue()
        assertThat(room.belongsInChat(message(owner)) { null }).isFalse()
        assertThat(room.belongsInChat(message(fan)) { null }).isTrue()
    }

    @Test
    fun `reads the chat marker and relations from an event's JSON`() {
        val event = JSONObject()
            .put("event_id", "\$e")
            .put("sender", fan)
            .put("type", "m.room.message")
            .put(
                "content",
                JSONObject()
                    .put(SocialChat.CHAT_KEY, true)
                    .put("m.relates_to", JSONObject().put("m.in_reply_to", JSONObject().put("event_id", "\$parent"))),
            )
        assertThat(chatCandidateOf(event)).isEqualTo(ChatCandidate("\$e", fan, "m.room.message", true, null, "\$parent"))
    }

    @Test
    fun `follows the sender's latest edit of the marker`() {
        fun event(marked: Boolean) = JSONObject()
            .put("event_id", "\$e")
            .put("sender", fan)
            .put("type", "m.room.message")
            .put(
                "content",
                JSONObject().put("body", "hi").apply { if (marked) put(SocialChat.CHAT_KEY, true) }
                    .put("m.relates_to", JSONObject().put("m.in_reply_to", JSONObject().put("event_id", "\$parent"))),
            )
        fun edit(sender: String, marked: Boolean) = JSONObject()
            .put("sender", sender)
            .put(
                "content",
                JSONObject()
                    .put("m.new_content", JSONObject().put("body", "hi").apply { if (marked) put(SocialChat.CHAT_KEY, true) })
                    .put("m.relates_to", JSONObject().put("rel_type", "m.replace").put("event_id", "\$e")),
            )
        // An edit dropping the marker makes it a post again; one adding it moves it to the chat
        assertThat(chatCandidateOf(event(marked = true), edit(fan, marked = false))?.chatMarked).isFalse()
        assertThat(chatCandidateOf(event(marked = false), edit(fan, marked = true))?.chatMarked).isTrue()
        // Only the sender's own edits count
        assertThat(chatCandidateOf(event(marked = true), edit(owner, marked = false))?.chatMarked).isTrue()
        assertThat(chatCandidateOf(event(marked = false), edit(owner, marked = true))?.chatMarked).isFalse()
        // Relations stay the original's
        assertThat(chatCandidateOf(event(marked = false), edit(fan, marked = true))?.inReplyToId).isEqualTo("\$parent")
    }

    @Test
    fun `a post follows the sender's latest edit of the marker`() {
        val original = JSONObject()
            .put("event_id", "\$e")
            .put("sender", fan)
            .put("type", "m.room.message")
            .put("content", JSONObject().put("msgtype", "m.text").put("body", "hi").put(SocialChat.CHAT_KEY, true))
            .toString()
        fun edit(sender: String) = JSONObject()
            .put("sender", sender)
            .put(
                "content",
                JSONObject()
                    .put("m.new_content", JSONObject().put("msgtype", "m.text").put("body", "edited"))
                    .put("m.relates_to", JSONObject().put("rel_type", "m.replace").put("event_id", "\$e")),
            )
            .toString()
        assertThat(SocialPostParser.parse(original)?.chatMarked).isTrue()
        assertThat(SocialPostParser.parse(original, edit(fan))?.chatMarked).isFalse()
        // Someone else's edit changes nothing
        val notTheirs = SocialPostParser.parse(original, edit(owner))
        assertThat(notTheirs?.chatMarked).isTrue()
        assertThat(notTheirs?.isEdited).isFalse()
    }

    // Marking

    @Test
    fun `marks what's sent from the chat, but not a thread reply`() {
        assertThat(SocialChat.withChatMarker(JSONObject().put("body", "hi")).opt(SocialChat.CHAT_KEY)).isEqualTo(true)
        val reply = JSONObject().put("body", "hi").put("m.relates_to", JSONObject().put("rel_type", "m.thread").put("event_id", "\$root"))
        assertThat(SocialChat.withChatMarker(reply).has(SocialChat.CHAT_KEY)).isFalse()
    }

    // Posting choices

    @Test
    fun `reads a room without a choice as not having made one`() {
        assertThat(rules("profile", null).postingMode).isNull()
        assertThat(rules("group", null).postingMode).isNull()
    }

    @Test
    fun `shows the level a room behaves as when it hasn't set one`() {
        assertThat(rules("profile", levels("users" to users(owner to 99))).rootPostLevelForSettings()).isEqualTo(99)
        assertThat(rules("group", levels("users_default" to 1)).rootPostLevelForSettings()).isEqualTo(1)
        assertThat(rules("group", levels("events" to rootPost(10))).rootPostLevelForSettings()).isEqualTo(10)
    }

    @Test
    fun `reads the old closed toggle as members not sending at all`() {
        assertThat(rules("group", levels("events_default" to 10)).postingMode).isEqualTo(SocialPostingMode.Closed)
    }

    @Test
    fun `round-trips each choice through the power levels`() {
        SocialPostingMode.entries.forEach { mode ->
            assertThat(rules("group", withMode(mode, "users" to users(owner to 100))).postingMode).isEqualTo(mode)
        }
    }

    @Test
    fun `keeps everything else when making a choice`() {
        val content = withMode(SocialPostingMode.Trusted, "users" to users(owner to 100), "ban" to 50, "events" to JSONObject().put("m.reaction", 0))
        assertThat(content.getJSONObject("users").getInt(owner)).isEqualTo(100)
        assertThat(content.getInt("ban")).isEqualTo(50)
        assertThat(content.getInt("users_default")).isEqualTo(1)
        assertThat(content.getInt("events_default")).isEqualTo(0)
        assertThat(content.getJSONObject("events").getInt("m.reaction")).isEqualTo(0)
        assertThat(content.getJSONObject("events").getInt(SocialChat.ROOT_POST_LEVEL_KEY)).isEqualTo(10)
    }

    @Test
    fun `lets members chat but not post when only trusted members post`() {
        val room = rules("group", withMode(SocialPostingMode.Trusted, "users" to users(owner to 100, mod to 10)))
        assertThat(room.canPostAtRoot(fan)).isFalse()
        assertThat(room.canPostAtRoot(mod)).isTrue()
    }

    @Test
    fun `a room without a choice behaves as the nearest one, without having made it`() {
        val profile = rules("profile", levels("users" to users(owner to 99)))
        assertThat(profile.postingMode).isNull()
        assertThat(profile.effectivePostingMode).isEqualTo(SocialPostingMode.Trusted)
        assertThat(rules("group", levels()).effectivePostingMode).isEqualTo(SocialPostingMode.Anyone)
    }

    @Test
    fun `sets the posting level alone, keeping everything else`() {
        val content = SocialChat.withRootPostLevel(levels("users_default" to 0, "events" to JSONObject().put("m.reaction", 0)), 50)
        assertThat(content.getInt("users_default")).isEqualTo(0)
        assertThat(content.getJSONObject("events").getInt("m.reaction")).isEqualTo(0)
        assertThat(content.getJSONObject("events").getInt(SocialChat.ROOT_POST_LEVEL_KEY)).isEqualTo(50)
    }
}
