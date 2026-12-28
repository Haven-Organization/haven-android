/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.impl.data.RawReaction
import io.element.android.features.social.impl.data.reactionSummaries
import io.element.android.libraries.emoji.api.imagepacks.ReactionShortcode
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Custom emoji reactions carry their shortcode (MSC4027), like Element sends them. */
@RunWith(RobolectricTestRunner::class)
class ReactionShortcodeTest {
    @Test
    fun `a custom emoji reaction has its shortcode with colons`() {
        val content = SocialContentBuilder.reaction("\$post", "mxc://example.org/cat", "3")
        assertThat(content.optJSONObject("m.relates_to")?.optString("key")).isEqualTo("mxc://example.org/cat")
        assertThat(content.optString("shortcode")).isEqualTo(":3:")
        assertThat(content.optString("com.beeper.reaction.shortcode")).isEqualTo(":3:")
    }

    @Test
    fun `a shortcode with colons is kept as it is`() {
        assertThat(SocialContentBuilder.reaction("\$post", "mxc://example.org/cat", ":3:").optString("shortcode")).isEqualTo(":3:")
    }

    @Test
    fun `no shortcode adds nothing`() {
        val content = SocialContentBuilder.reaction("\$post", "👍", null)
        assertThat(content.has("shortcode")).isFalse()
        assertThat(content.has("com.beeper.reaction.shortcode")).isFalse()
    }

    @Test
    fun `the shortcode is read from either field`() {
        assertThat(ReactionShortcode.fromContent(JSONObject().put("shortcode", ":a:"))).isEqualTo(":a:")
        assertThat(ReactionShortcode.fromContent(JSONObject().put("com.beeper.reaction.shortcode", ":b:"))).isEqualTo(":b:")
        assertThat(ReactionShortcode.fromContent(JSONObject())).isNull()
    }

    @Test
    fun `a summary keeps a shortcode from its reactions`() {
        val summaries = reactionSummaries(
            listOf(
                RawReaction("mxc://example.org/cat", "@a:example.org", 1),
                RawReaction("mxc://example.org/cat", "@b:example.org", 2, ":3:"),
            ),
            me = "@me:example.org",
        )
        assertThat(summaries.single().shortcode).isEqualTo(":3:")
    }
}
