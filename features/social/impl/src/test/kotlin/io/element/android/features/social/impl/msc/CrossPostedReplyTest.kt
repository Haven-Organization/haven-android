/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Cross-posted replies, by the original content, as Haven web's isReplyCrossPost. */
@RunWith(RobolectricTestRunner::class)
class CrossPostedReplyTest {
    private fun relation(relType: String) = JSONObject()
        .put("rel_type", relType)
        .put("event_id", "\$post")
        .put("room_id", "!room:example.org")

    private fun event(content: JSONObject) = JSONObject()
        .put("type", "m.room.message")
        .put("event_id", "\$reply")
        .put("sender", "@me:example.org")
        .put("content", content)

    private fun text(body: String) = JSONObject().put("msgtype", "m.text").put("body", body)

    @Test
    fun `a reply relation makes a cross-posted reply`() {
        val post = SocialPostParser.parse(event(text("nice").put(Msc4501.RELATES_TO, relation(Msc4501.REL_TYPE_REPLY))).toString())!!
        assertThat(post.isWireCrossPostedReply).isTrue()
    }

    @Test
    fun `a repost or a plain post isn't one`() {
        assertThat(SocialPostParser.parse(event(text("look").put(Msc4501.RELATES_TO, relation(Msc4501.REL_TYPE_REPOST))).toString())!!.isWireCrossPostedReply)
            .isFalse()
        assertThat(SocialPostParser.parse(event(text("hello")).toString())!!.isWireCrossPostedReply).isFalse()
    }

    @Test
    fun `an edit without the relation keeps it one`() {
        val original = event(text("nice").put(Msc4501.RELATES_TO, relation(Msc4501.REL_TYPE_REPLY)))
        val edit = JSONObject()
            .put("type", "m.room.message")
            .put("sender", "@me:example.org")
            .put("content", text("* nicer").put("m.new_content", text("nicer")))
        val post = SocialPostParser.parse(original.toString(), edit.toString())!!
        assertThat(post.isWireCrossPostedReply).isTrue()
    }
}
