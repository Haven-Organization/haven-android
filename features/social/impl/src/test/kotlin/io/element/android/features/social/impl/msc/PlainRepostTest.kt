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

/** Plain reposts versus quotes, as Haven Desktop's isBareRepost. */
@RunWith(RobolectricTestRunner::class)
class PlainRepostTest {
    private fun repost(content: JSONObject, inline: Boolean = false, relType: String = Msc4501.REL_TYPE_REPOST): SocialPost {
        val relation = JSONObject()
            .put("rel_type", relType)
            .put("event_id", "\$post")
            .put("room_id", "!room:example.org")
            .apply { if (inline) put("content_inline", true) }
        val event = JSONObject()
            .put("type", "m.room.message")
            .put("event_id", "\$repost")
            .put("sender", "@me:example.org")
            .put("content", content.put(Msc4501.RELATES_TO, relation))
        return SocialPostParser.parse(event.toString())!!
    }

    private fun text(body: String) = JSONObject().put("msgtype", "m.text").put("body", body)

    @Test
    fun `nothing of the reposter's own is a plain repost`() {
        assertThat(repost(text("")).isPlainRepost).isTrue()
        assertThat(repost(text("https://matrix.to/#/!room:example.org/\$post")).isPlainRepost).isTrue()
        assertThat(repost(text("🔁 X boosted Y's post").put(Msc4501.BODY, "")).isPlainRepost).isTrue()
        assertThat(repost(JSONObject().put("msgtype", "m.image").put("body", "a.png"), inline = true).isPlainRepost).isTrue()
    }

    @Test
    fun `words or media of the reposter's own make a quote`() {
        assertThat(repost(text("look at this")).isPlainRepost).isFalse()
        assertThat(repost(text("https://matrix.to/#/!room:example.org/\$post").put(Msc4501.BODY, "look")).isPlainRepost).isFalse()
        val picture = JSONObject().put("msgtype", "m.image").put("body", "").put("url", "mxc://example.org/a").put(Msc4501.BODY, "")
        assertThat(repost(picture).isPlainRepost).isFalse()
        assertThat(repost(picture).isQuotePost).isTrue()
    }

    private fun picture() = JSONObject()
        .put("msgtype", "m.image")
        .put("url", "mxc://example.org/a")
        .put("body", "\n\n🔁 reposted @y@example.social's post:\n> hello\nhttps://matrix.to/#/!room:example.org/\$post")
        .put("format", "org.matrix.custom.html")
        .put("formatted_body", "<p>🔁 reposted <a href=\"https://matrix.to/#/@y:example.org\">Y</a>'s post:</p><blockquote>hello</blockquote>")

    @Test
    fun `a media-only quote with an empty social body has no caption and is a quote`() {
        val post = repost(picture().put(Msc4501.BODY, ""))
        assertThat(post.isQuotePost).isTrue()
        assertThat(post.content.body).isEmpty()
        assertThat(post.content.formattedBody).isNull()
        assertThat(post.content.media).isNotNull()
    }

    @Test
    fun `an older media-only quote or reply's bridge fallback isn't its caption`() {
        for (relType in listOf(Msc4501.REL_TYPE_REPOST, Msc4501.REL_TYPE_REPLY)) {
            val post = repost(picture(), relType = relType)
            assertThat(post.content.body).isEmpty()
            assertThat(post.content.formattedBody).isNull()
        }
        val reply = repost(picture().put("body", "⤵️ Reply to @y@example.social's post:\n> hello"), relType = Msc4501.REL_TYPE_REPLY)
        assertThat(reply.content.body).isEmpty()
        assertThat(repost(picture()).isQuotePost).isTrue()
    }

    @Test
    fun `a media quote's own caption stays`() {
        val post = repost(picture().put("body", "my caption").apply { remove("format"); remove("formatted_body") })
        assertThat(post.content.body).isEqualTo("my caption")
    }
}
