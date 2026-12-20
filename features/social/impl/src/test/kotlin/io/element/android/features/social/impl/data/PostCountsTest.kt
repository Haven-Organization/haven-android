/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.impl.msc.SocialPostParser
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.room.FakeBaseRoom
import io.element.android.libraries.matrix.test.room.aRoomInfo
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PostCountsTest {
    private fun countsEvent(content: JSONObject, type: String = PostCountsEvents.TYPE) = JSONObject()
        .put("type", type)
        .put("sender", "@bluesky:example.org")
        .put("origin_server_ts", 1000L)
        .put("content", content.put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", "\$post")))

    private fun post(likes: Int = 0, reposts: Int = 0, replies: Int = 0, reactions: List<ReactionSummary> = emptyList()) = FeedPost(
        key = "k",
        roomId = RoomId("!room:example.org"),
        eventId = EventId("\$post"),
        transactionId = null,
        sender = UserId("@author:example.org"),
        senderName = null,
        senderAvatarUrl = null,
        timestamp = 0,
        isOwn = false,
        post = SocialPostParser.parse(
            JSONObject().put("type", "m.room.message").put("event_id", "\$post").put("sender", "@author:example.org")
                .put("content", JSONObject().put("msgtype", "m.text").put("body", "hi")).toString()
        )!!,
        contentJson = null,
        likeCount = likes,
        likedByMe = false,
        repostCount = reposts,
        repostedByMe = false,
        reactions = reactions,
        replyCount = replies,
    )

    @Test
    fun `reads a post counts event`() {
        val parsed = PostCountsEvents.parse(
            countsEvent(
                JSONObject()
                    .put("likes", 4317)
                    .put("reposts", 597)
                    .put("replies", 83)
                    .put("quotes", 29)
                    .put("reactions", JSONArray().put(JSONObject().put("key", ":blob:").put("count", 3).put("mxc", "mxc://example.org/blob")))
                    .put("matrix_excluded", JSONArray().put("likes"))
                    .put("source", "https://public.api.bsky.app"),
            )
        )!!
        assertThat(parsed.postId).isEqualTo("\$post")
        assertThat(parsed.sender).isEqualTo("@bluesky:example.org")
        assertThat(parsed.counts).isEqualTo(
            ExternalCounts(
                likes = 4317,
                reposts = 597,
                replies = 83,
                quotes = 29,
                reactions = listOf(ExternalReaction(":blob:", 3, "mxc://example.org/blob")),
                matrixExcluded = setOf("likes"),
                sentAt = 1000L,
            )
        )
    }

    @Test
    fun `a missing field is unknown, and anything else isn't a counts event`() {
        val parsed = PostCountsEvents.parse(countsEvent(JSONObject().put("likes", 2)))!!
        assertThat(parsed.counts.reposts).isNull()
        assertThat(parsed.counts.quotes).isNull()
        assertThat(PostCountsEvents.parse(countsEvent(JSONObject().put("likes", 2), type = "m.room.message"))).isNull()
        val notAReference = countsEvent(JSONObject()).apply {
            getJSONObject("content").put("m.relates_to", JSONObject().put("rel_type", "m.annotation").put("event_id", "\$post"))
        }
        assertThat(PostCountsEvents.parse(notAReference)).isNull()
    }

    @Test
    fun `totals take the larger number, unless the bridge left the Matrix side out`() {
        val post = post(likes = 10, reposts = 2, replies = 5)
        val totals = totalsOf(post, ExternalCounts(likes = 8, reposts = 3, replies = 4, quotes = 7))
        assertThat(totals.likes).isEqualTo(10)
        assertThat(totals.reposts).isEqualTo(3)
        assertThat(totals.replies).isEqualTo(5)
        assertThat(totals.quotes).isEqualTo(7)
        val excluded = totalsOf(post, ExternalCounts(likes = 8, reposts = 3, matrixExcluded = setOf("likes")))
        assertThat(excluded.likes).isEqualTo(18)
        assertThat(excluded.reposts).isEqualTo(3)
        assertThat(excluded.replies).isEqualTo(5)
        assertThat(totalsOf(post, null).quotes).isEqualTo(0)
    }

    @Test
    fun `likes include 👍 in any skin tone`() {
        val post = post(
            likes = 1,
            reactions = listOf(ReactionSummary("👍", 1, false), ReactionSummary("👍🏽", 2, false)),
        )
        assertThat(isLikeKey("👍🏽")).isTrue()
        assertThat(isLikeKey("👍️")).isTrue()
        assertThat(isLikeKey("👎")).isFalse()
        assertThat(totalsOf(post, ExternalCounts(likes = 2)).likes).isEqualTo(3)
    }

    @Test
    fun `reactions match by key or custom emoji image, and new ones are added`() {
        val post = post(reactions = listOf(ReactionSummary("🔥", 2, true), ReactionSummary("mxc://example.org/blob", 1, false)))
        val totals = totalsOf(
            post,
            ExternalCounts(
                reactions = listOf(
                    ExternalReaction("🔥", 5),
                    ExternalReaction(":blob:", 4, "mxc://example.org/blob"),
                    ExternalReaction("🎉", 3),
                ),
            ),
        )
        assertThat(totals.reactions.map { it.key to it.count }).containsExactly(
            "🔥" to 5,
            "mxc://example.org/blob" to 4,
            "🎉" to 3,
        ).inOrder()
        assertThat(totals.reactions.first().byMe).isTrue()
    }

    @Test
    fun `reposts count each person once, by reaction or repost`() {
        val ghost = "@bluesky_alice:example.org"
        val post = post(
            reposts = 1,
            reactions = listOf(
                ReactionSummary("\uD83D\uDD01", 1, false, listOf(ReactionSender(UserId(ghost), 1))),
            ),
        )
        // The ghost's repost card and 🔁 reaction are one repost; another user's card is another
        assertThat(totalsOf(post, null, setOf(ghost, "@bob:example.org")).reposts).isEqualTo(2)
        assertThat(totalsOf(post, null).reposts).isEqualTo(1)
        // The network's number, minus the Matrix side when it says so
        assertThat(totalsOf(post, ExternalCounts(reposts = 10, matrixExcluded = setOf("reposts")), setOf(ghost)).reposts).isEqualTo(11)
    }

    @Test
    fun `a quoter's 🔁 isn't a repost`() {
        val quoter = "@carol:example.org"
        val post = post(
            reposts = 2,
            reactions = listOf(
                ReactionSummary("\uD83D\uDD01", 2, false, listOf(ReactionSender(UserId(quoter), 1), ReactionSender(UserId("@dan:example.org"), 2))),
            ),
        )
        assertThat(totalsOf(post, null, quoteRecordSenders = setOf(quoter)).reposts).isEqualTo(1)
        assertThat(totalsOf(post, null).reposts).isEqualTo(2)
    }

    @Test
    fun `likes and reposts sent since the counts are added to the network's`() {
        val me = "@me:example.org"
        val like = "\uD83D\uDC4D"
        val repost = "\uD83D\uDD01"
        val counts = ExternalCounts(likes = 15_924, reposts = 300, sentAt = 1000L)
        // Before the counts: already in the network's number
        val old = post(likes = 1, reactions = listOf(ReactionSummary(like, 1, false, listOf(ReactionSender(UserId("@a:example.org"), 500)))))
        assertThat(totalsOf(old, counts).likes).isEqualTo(15_924)
        // After them: not yet
        val liked = post(likes = 1, reactions = listOf(ReactionSummary(like, 1, true, listOf(ReactionSender(UserId(me), 2000)))))
        assertThat(totalsOf(liked, counts, me = me).likes).isEqualTo(15_925)
        // Still on its way, and its unlike
        assertThat(totalsOf(post(), counts, me = me, pendingLike = true).likes).isEqualTo(15_925)
        assertThat(totalsOf(liked, counts, me = me, pendingLike = false).likes).isEqualTo(15_924)
        // Reposts: a 🔁 since the counts, and the user's own on its way, its record noted already
        val reposted = post(reposts = 1, reactions = listOf(ReactionSummary(repost, 1, false, listOf(ReactionSender(UserId("@b:example.org"), 3000)))))
        assertThat(totalsOf(reposted, counts).reposts).isEqualTo(301)
        assertThat(totalsOf(reposted, counts, repostRecordSenders = setOf(me), me = me, pendingRepost = true).reposts).isEqualTo(302)
        // Without when they were sent, or when the Matrix side adds up anyway: as before
        assertThat(totalsOf(liked, counts.copy(sentAt = null), me = me).likes).isEqualTo(15_924)
        assertThat(totalsOf(liked, counts.copy(matrixExcluded = setOf("likes")), me = me).likes).isEqualTo(15_925)
    }

    @Test
    fun `an emoji reaction sent since the counts is added to the network's`() {
        val post = post(reactions = listOf(ReactionSummary("🔥", 1, true, listOf(ReactionSender(UserId("@me:example.org"), 2000)))))
        val counts = ExternalCounts(reactions = listOf(ExternalReaction("🔥", 5)), sentAt = 1000L)
        assertThat(totalsOf(post, counts).reactions.single().count).isEqualTo(6)
        assertThat(totalsOf(post, counts.copy(sentAt = 3000L)).reactions.single().count).isEqualTo(5)
    }

    @Test
    fun `counts are shortened on buttons`() {
        assertThat(compactCount(83)).isEqualTo("83")
        assertThat(compactCount(4317)).isEqualTo("4.3K")
        assertThat(compactCount(4000)).isEqualTo("4K")
        assertThat(compactCount(12500)).isEqualTo("12K")
        assertThat(compactCount(1_250_000)).isEqualTo("1.2M")
    }

    private val roomId = RoomId("!room:example.org")
    private val bridgeState = JSONObject().put("type", "m.bridge").put("state_key", "x")
        .put("content", JSONObject().put("bridgebot", "@bluesky:example.org"))

    private fun sendersState(vararg senders: Any?) = JSONObject().put("type", PostCountsEvents.SENDERS_TYPE).put("state_key", "")
        .put("event_id", "\$list").put("sender", "@bluesky:example.org")
        .put("content", JSONObject().put("senders", JSONArray(senders.toList())))

    private fun countsFrom(sender: String, likes: Int, at: Long) =
        countsEvent(JSONObject().put("likes", likes)).put("sender", sender).put("origin_server_ts", at)

    private class StoreSetup(roomId: RoomId, var state: () -> Result<List<String>>) {
        var reads = 0
        private val room = FakeBaseRoom().apply {
            fetchFullRoomStateResult = {
                reads++
                state()
            }
        }
        private val client = FakeMatrixClient().apply {
            getRoomInfoLambda = { Result.success(aRoomInfo()) }
            givenGetRoomResult(roomId, room)
        }
        val store = PostCountsStore(client, SocialHttpApi(client, OkHttpClient()))
    }

    @Test
    fun `the room's list says whose counts to believe, else its bridge state`() {
        val bridge = bridgeState.toString()
        assertThat(PostCountsEvents.trustedSenders(listOf(bridge))).containsExactly("@bluesky:example.org")
        assertThat(PostCountsEvents.trustedSenders(listOf(bridge, sendersState("@fediverse:example.org", 3, null, "@nostr:example.org").toString())))
            .containsExactly("@fediverse:example.org", "@nostr:example.org")
        // An empty or broken list is still the room's: no one's are believed
        assertThat(PostCountsEvents.trustedSenders(listOf(bridge, sendersState().toString()))).isEmpty()
        assertThat(PostCountsEvents.trustedSenders(listOf(bridge, sendersState().put("content", JSONObject()).toString()))).isEmpty()
        assertThat(PostCountsEvents.trustedSenders(emptyList())).isEmpty()
    }

    @Test
    fun `newer counts from someone not listed don't hide the bridge's`() = runTest {
        val setup = StoreSetup(roomId) { Result.success(listOf(sendersState("@bluesky:example.org", "@fediverse:example.org").toString())) }
        setup.store.accept(roomId, countsFrom("@bluesky:example.org", 5, at = 1000))
        setup.store.accept(roomId, countsFrom("@mallory:example.org", 999, at = 5000))
        assertThat(setup.store.countsOf(roomId, "\$post")?.likes).isEqualTo(5)
        // The newest of those listed
        setup.store.accept(roomId, countsFrom("@fediverse:example.org", 7, at = 2000))
        assertThat(setup.store.countsOf(roomId, "\$post")?.likes).isEqualTo(7)
        // Read again once for the stranger, not each time
        assertThat(setup.reads).isEqualTo(2)
    }

    @Test
    fun `a bridge added to the list later is believed`() = runTest {
        val setup = StoreSetup(roomId) { Result.success(listOf(sendersState("@bluesky:example.org").toString())) }
        setup.store.accept(roomId, countsFrom("@bluesky:example.org", 5, at = 1000))
        assertThat(setup.store.countsOf(roomId, "\$post")?.likes).isEqualTo(5)
        setup.state = { Result.success(listOf(sendersState("@bluesky:example.org", "@nostr:example.org").toString())) }
        setup.store.accept(roomId, countsFrom("@nostr:example.org", 8, at = 2000))
        assertThat(setup.store.countsOf(roomId, "\$post")?.likes).isEqualTo(8)
    }

    @Test
    fun `a change to the list coming in is taken up`() = runTest {
        val setup = StoreSetup(roomId) { Result.success(listOf(bridgeState.toString())) }
        setup.store.accept(roomId, countsFrom("@bluesky:example.org", 5, at = 1000))
        assertThat(setup.store.countsOf(roomId, "\$post")?.likes).isEqualTo(5)
        val list = sendersState("@fediverse:example.org")
        setup.state = { Result.success(listOf(bridgeState.toString(), list.toString())) }
        setup.store.accept(roomId, list)
        assertThat(setup.store.countsOf(roomId, "\$post")).isNull()
    }

    @Test
    fun `no counts are believed when the room's state can't be read`() = runTest {
        val setup = StoreSetup(roomId) { Result.failure(IllegalStateException("offline")) }
        setup.store.accept(roomId, countsFrom("@bluesky:example.org", 5, at = 1000))
        assertThat(setup.store.countsOf(roomId, "\$post")).isNull()
        assertThat(setup.store.countsOf(roomId, "\$post")).isNull()
        assertThat(setup.reads).isEqualTo(1)
    }
}
