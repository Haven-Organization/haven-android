/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.impl.msc.PostFallback.RelatedPost
import io.element.android.libraries.matrix.ui.formattedname.formattedNameMessageHtml
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven Desktop's postFallback.test.ts, case for case: the same output, byte for byte. */
@RunWith(RobolectricTestRunner::class)
class PostFallbackTest {
    private val bob = RelatedPost(
        eventId = "\$original:example.org",
        roomId = "!originalroom:example.org",
        sender = "@bob:example.org",
        displayname = "Bob",
        via = listOf("example.org"),
    )
    private val link = "https://matrix.to/#/!originalroom:example.org/\$original:example.org?via=example.org"
    private val bobHtml = "<a href=\"https://matrix.to/#/@bob:example.org\">Bob</a>"
    private val postHtml = "<a href=\"$link\">post</a>"

    /** Sorted keys and no escaped slashes: the same text for the same JSON, as the test compares it. */
    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(value.opt(it)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
        is String -> JSONObject.quote(value).replace("\\/", "/")
        else -> value.toString()
    }

    private fun assertJsonEquals(actual: JSONObject, expected: String) {
        assertThat(canonical(actual)).isEqualTo(canonical(JSONObject(expected)))
    }

    private fun assertJsonContains(actual: JSONObject, expected: JSONObject) {
        expected.keys().forEach { key -> assertThat(canonical(actual.opt(key))).isEqualTo(canonical(expected.opt(key))) }
    }

    @Test
    fun `sends a plain repost as a link, the header line and the post`() {
        val post = bob.copy(content = JSONObject().put("msgtype", "m.text").put("body", "This is the original post"))
        assertJsonEquals(
            PostFallback.plainRepostContent(post, true),
            JSONObject()
                .put("msgtype", "m.text")
                .put("body", link)
                .put("format", "org.matrix.custom.html")
                .put("formatted_body", "<p>🔁 reposted $bobHtml's $postHtml:</p><blockquote>This is the original post</blockquote>")
                .put("org.matrix.msc4501.social.body", "This is the original post")
                .put("org.matrix.msc4501.social.formatted_body", "This is the original post")
                .toString(),
        )
    }

    @Test
    fun `copies a reposted picture, and leaves out a caption that's only its name`() {
        val post = bob.copy(
            content = JSONObject()
                .put("msgtype", "m.image")
                .put("body", "cat.jpg")
                .put("url", "mxc://example.org/cat")
                .put("info", JSONObject().put("w", 800))
                .put("sender", "x"),
        )
        assertJsonEquals(
            PostFallback.plainRepostContent(post, true),
            JSONObject()
                .put("msgtype", "m.image")
                .put("body", link)
                .put("url", "mxc://example.org/cat")
                .put("info", JSONObject().put("w", 800))
                .put("filename", "cat.jpg")
                .put("format", "org.matrix.custom.html")
                .put("formatted_body", "<p>🔁 reposted $bobHtml's $postHtml:</p>")
                .toString(),
        )
    }

    @Test
    fun `copies a quote post's own words and media, without its relation`() {
        val content = JSONObject()
            .put("msgtype", "m.image")
            .put("body", link)
            .put("url", "mxc://example.org/mom")
            .put("filename", "mom.jpg")
            .put("org.matrix.msc4501.social.body", "Day 30")
            .put("org.matrix.msc4501.social.relates_to", JSONObject().put("rel_type", "org.matrix.msc4501.social.repost"))
        assertThat(PostFallback.canRepostInline(content)).isTrue()
        val copy = PostFallback.plainRepostContent(bob.copy(content = content), true)
        assertJsonContains(
            copy,
            JSONObject()
                .put("msgtype", "m.image")
                .put("url", "mxc://example.org/mom")
                .put("filename", "mom.jpg")
                .put("org.matrix.msc4501.social.body", "Day 30"),
        )
        assertThat(copy.has("org.matrix.msc4501.social.relates_to")).isFalse()
    }

    @Test
    fun `keeps a bridged post's link to its original, as the bridges do`() {
        val links = "Other Attachments:<br><a href=\"https://cdn.example.org/b.jpg\">b.jpg</a><br>" +
            "<a href=\"https://cdn.example.org/c.webp\">c.webp</a>"
        val post = bob.copy(
            content = JSONObject()
                .put("msgtype", "m.image")
                .put("body", "Day 30\n\nOther Attachments:\n[b.jpg](https://cdn.example.org/b.jpg)")
                .put("format", "org.matrix.custom.html")
                .put("formatted_body", "Day 30<br><br>$links")
                .put("url", "mxc://example.org/mom")
                .put("external_url", "https://poa.st/objects/1")
                .put("org.matrix.msc4501.social.body", "Day 30")
                .put("org.matrix.msc4501.social.formatted_body", "Day 30"),
        )
        val copy = PostFallback.plainRepostContent(post, true)
        assertThat(copy.getString("formatted_body")).isEqualTo("<p>🔁 reposted $bobHtml's $postHtml:</p><blockquote>Day 30</blockquote>")
        assertThat(copy.getString("body")).isEqualTo(link)
        assertThat(copy.getString("external_url")).isEqualTo("https://poa.st/objects/1")
        assertThat(copy.getString("org.matrix.msc4501.social.formatted_body")).isEqualTo("Day 30")
    }

    @Test
    fun `gives a repost that can't be a copy no words of its own in a social client`() {
        val content = JSONObject()
            .put("msgtype", "m.text")
            .put("body", link)
            .put("org.matrix.msc4501.social.body", "")
            .put("org.matrix.msc4501.social.relates_to", JSONObject())
        assertThat(PostFallback.canRepostInline(content)).isFalse()
        assertThat(
            PostFallback.canRepostInline(JSONObject().put("msgtype", "m.text").put("body", link).put("org.matrix.msc4501.social.relates_to", JSONObject()))
        ).isFalse()
        assertThat(PostFallback.canRepostInline(JSONObject().put("msgtype", "m.location").put("body", "here"))).isFalse()
        assertJsonContains(
            PostFallback.plainRepostContent(bob.copy(content = content), false),
            JSONObject()
                .put("msgtype", "m.text")
                .put("body", link)
                .put("org.matrix.msc4501.social.body", "")
                .put("org.matrix.msc4501.social.formatted_body", ""),
        )
    }

    @Test
    fun `puts a quote post's header line and the quoted post after its own words`() {
        val content = JSONObject().put("msgtype", "m.text").put("body", "So true").put("format", "plain")
        PostFallback.addQuoteFallback(
            content,
            bob.copy(
                content = JSONObject()
                    .put("body", "Line one\nLine two")
                    .put("format", "org.matrix.custom.html")
                    .put("formatted_body", "Line <b>one</b>"),
            ),
        )
        assertJsonEquals(
            content,
            JSONObject()
                .put("msgtype", "m.text")
                .put("body", "So true\n\n🔁 reposted Bob's post:\n> Line one\n> Line two\n$link")
                .put("format", "org.matrix.custom.html")
                .put("formatted_body", "So true<p>🔁 reposted $bobHtml's $postHtml:</p><blockquote>Line <b>one</b></blockquote>")
                .put("org.matrix.msc4501.social.body", "So true")
                .put("org.matrix.msc4501.social.formatted_body", "So true")
                .toString(),
        )
    }

    @Test
    fun `puts a cross-posted reply's header line before its own words and a link after them`() {
        val content = JSONObject()
            .put("msgtype", "m.text")
            .put("body", "Agreed")
            .put("format", "org.matrix.custom.html")
            .put("formatted_body", "<b>Agreed</b>")
        PostFallback.addReplyFallback(content, bob.copy(content = JSONObject().put("body", "The post")))
        assertJsonEquals(
            content,
            JSONObject()
                .put("msgtype", "m.text")
                .put("body", "⤵️ Reply to Bob's post:\n\nAgreed\n\n$link")
                .put("format", "org.matrix.custom.html")
                .put("formatted_body", "<p>⤵️ Reply to $bobHtml's $postHtml:</p><b>Agreed</b>")
                .put("org.matrix.msc4501.social.body", "Agreed")
                .put("org.matrix.msc4501.social.formatted_body", "<b>Agreed</b>")
                .toString(),
        )
    }

    @Test
    fun `names the author by their user ID without a display name, and escapes what it puts in HTML`() {
        val content = JSONObject().put("msgtype", "m.text").put("body", "a < b")
        PostFallback.addReplyFallback(content, bob.copy(displayname = null, via = emptyList()))
        assertThat(content.getString("body")).isEqualTo(
            "⤵️ Reply to @bob:example.org's post:\n\na < b\n\nhttps://matrix.to/#/!originalroom:example.org/\$original:example.org",
        )
        assertThat(content.getString("formatted_body")).contains("a &lt; b")
    }

    @Test
    fun `leaves media without words of its own as it is`() {
        val content = JSONObject().put("msgtype", "m.image").put("body", "cat.jpg").put("filename", "cat.jpg")
        PostFallback.addQuoteFallback(content, bob.copy(content = JSONObject().put("body", "x")))
        assertJsonEquals(content, JSONObject().put("msgtype", "m.image").put("body", "cat.jpg").put("filename", "cat.jpg").toString())
    }

    @Test
    fun `reads a post's own words from social body first`() {
        val own = PostFallback.ownText(
            JSONObject()
                .put("body", "⤵️ Reply to X's post:\n\nhi")
                .put("format", "org.matrix.custom.html")
                .put("formatted_body", "<p>header</p>hi")
                .put("org.matrix.msc4501.social.body", "hi"),
        )
        assertThat(own).isEqualTo(PostFallback.OwnText("hi", "hi"))
    }

    @Test
    fun `a plain repost of a bridged picture matches Haven Desktop's real event`() {
        val roomId = "!fmnY98pMdQUfh7Wjd9y1xPQdsTGLuiqy7YcAg81JveU"
        val eventId = "\$iWjA0Fm34Ra0loRDQGUlyl0AzAA-hezujChfQFwwf3A"
        val sender = "@fedi_shadowbroker2135_poa.st:glowers.club"
        val name = "YuleBroker :swastika: 🇵🇸"
        val words = "On the first day of #Yurimas my timeline gave to me...\nA Waldbrand disappointed in me."
        val wordsHtml = "On the first day of #Yurimas my timeline gave to me...<br>A Waldbrand disappointed in me."
        val filename = "b6cef7a7ad61dadab5b5f32751dd3611a1a10f72f5e3e5a7c2d100a3f6a07016.png"
        // The bridged post, as the bridge sends it
        val original = JSONObject()
            .put("msgtype", "m.image")
            .put("body", "$words\n\nOther Attachments:\n[a.png](https://cdn.example.org/a.png)")
            .put("format", "org.matrix.custom.html")
            .put("formatted_body", "$wordsHtml<br><br>Other Attachments:<br><a href=\"https://cdn.example.org/a.png\">a.png</a>")
            .put("filename", filename)
            .put("url", "mxc://glowers.club/uXTEMZhjIhgJAyobqkcKTnJG")
            .put("info", JSONObject().put("h", 2432).put("mimetype", "image/png").put("w", 1664))
            .put("external_url", "https://poa.st/objects/99481f9f-0337-4575-9d79-79f106a7d5e3")
            .put("org.matrix.msc4501.social.body", words)
            .put("org.matrix.msc4501.social.formatted_body", wordsHtml)
        val related = RelatedPost(eventId, roomId, sender, name, listOf("glowers.club"), original)
        val inline = PostFallback.canRepostInline(original)
        assertThat(inline).isTrue()
        val content = PostFallback.plainRepostContent(related, inline)
            .put(Msc4501.RELATES_TO, PostFallback.relatesTo(Msc4501.REL_TYPE_REPOST, related, inline = inline))
        // Haven Desktop's event, as the user sent it
        assertJsonEquals(
            content,
            """{"body":"https://matrix.to/#/!fmnY98pMdQUfh7Wjd9y1xPQdsTGLuiqy7YcAg81JveU/${'$'}iWjA0Fm34Ra0loRDQGUlyl0AzAA-hezujChfQFwwf3A?via=glowers.club","external_url":"https://poa.st/objects/99481f9f-0337-4575-9d79-79f106a7d5e3","filename":"b6cef7a7ad61dadab5b5f32751dd3611a1a10f72f5e3e5a7c2d100a3f6a07016.png","format":"org.matrix.custom.html","formatted_body":"<p>🔁 reposted <a href=\"https://matrix.to/#/@fedi_shadowbroker2135_poa.st:glowers.club\">YuleBroker :swastika: 🇵🇸</a>'s <a href=\"https://matrix.to/#/!fmnY98pMdQUfh7Wjd9y1xPQdsTGLuiqy7YcAg81JveU/${'$'}iWjA0Fm34Ra0loRDQGUlyl0AzAA-hezujChfQFwwf3A?via=glowers.club\">post</a>:</p><blockquote>On the first day of #Yurimas my timeline gave to me...<br>A Waldbrand disappointed in me.</blockquote>","info":{"h":2432,"mimetype":"image/png","w":1664},"msgtype":"m.image","org.matrix.msc4501.social.body":"On the first day of #Yurimas my timeline gave to me...\nA Waldbrand disappointed in me.","org.matrix.msc4501.social.formatted_body":"On the first day of #Yurimas my timeline gave to me...<br>A Waldbrand disappointed in me.","org.matrix.msc4501.social.relates_to":{"content_inline":true,"displayname":"YuleBroker :swastika: 🇵🇸","event_id":"${'$'}iWjA0Fm34Ra0loRDQGUlyl0AzAA-hezujChfQFwwf3A","rel_type":"org.matrix.msc4501.social.repost","room_id":"!fmnY98pMdQUfh7Wjd9y1xPQdsTGLuiqy7YcAg81JveU","sender":"@fedi_shadowbroker2135_poa.st:glowers.club","via":["glowers.club"]},"url":"mxc://glowers.club/uXTEMZhjIhgJAyobqkcKTnJG"}""",
        )
        // Fields in Desktop's order, as sent
        assertThat(content.getJSONObject(Msc4501.RELATES_TO).keys().asSequence().toList())
            .containsExactly("rel_type", "event_id", "room_id", "via", "sender", "displayname", "content_inline").inOrder()
    }

    @Test
    fun `writes the author's formatted name into the header line's link, and the plain name in body`() {
        val emoji = "<img data-mx-emoticon height=\"32\" src=\"mxc://example.org/abc\" alt=\":blob:\" title=\":blob:\" />"
        val post = bob.copy(
            displayname = "Bob :blob:",
            formattedDisplayName = "<b>Bob</b> $emoji",
            content = JSONObject().put("msgtype", "m.text").put("body", "original"),
        )
        val content = JSONObject().put("msgtype", "m.text").put("body", "my take")
        PostFallback.addQuoteFallback(content, post)
        assertThat(content.getString("formatted_body")).isEqualTo(
            "my take<p>🔁 reposted <a href=\"https://matrix.to/#/@bob:example.org\"><b>Bob</b> $emoji</a>'s $postHtml:</p>" +
                "<blockquote>original</blockquote>",
        )
        assertThat(content.getString("body")).isEqualTo("my take\n\n🔁 reposted Bob :blob:'s post:\n> original\n$link")
    }

    // Haven Desktop's formattedDisplayName.test.ts, formattedNameMessageHtml
    private fun html(formattedBody: String) = JSONObject().put("format", "org.matrix.custom.html").put("formatted_body", formattedBody)
    private val emojiTag = "<img data-mx-emoticon src=\"mxc://example.org/abc\" alt=\":blobcat:\" title=\":blobcat:\">"

    @Test
    fun `formatted name keeps custom emoji as mxc images in the composer's form, and the formatting tags`() {
        assertThat(formattedNameMessageHtml(html("<b>Yule</b>Broker $emojiTag 🇵🇸"), "YuleBroker :blobcat: 🇵🇸")).isEqualTo(
            "<b>Yule</b>Broker " +
                "<img data-mx-emoticon height=\"32\" src=\"mxc://example.org/abc\" alt=\":blobcat:\" title=\":blobcat:\" />" +
                " 🇵🇸",
        )
    }

    @Test
    fun `formatted name escapes text and falls back to alt for a missing title`() {
        assertThat(
            formattedNameMessageHtml(html("A &amp; \"B\" <img data-mx-emoticon src=\"mxc://example.org/abc\" alt=\":x:\">"), "A & \"B\" :x:"),
        ).isEqualTo(
            "A &amp; &quot;B&quot; <img data-mx-emoticon height=\"32\" src=\"mxc://example.org/abc\" alt=\":x:\" title=\":x:\" />",
        )
    }

    @Test
    fun `formatted name writes an image that isn't a custom emoji as its alt text, and drops other tags`() {
        assertThat(formattedNameMessageHtml(html("<a href=\"https://x\">Al</a><img src=\"https://x/y.png\" alt=\"ice\">"), "Alice"))
            .isEqualTo("Alice")
    }

    @Test
    fun `formatted name refuses one that doesn't read as the plain name`() {
        assertThat(formattedNameMessageHtml(html("<b>Mallory</b>"), "Alice")).isNull()
        assertThat(formattedNameMessageHtml(JSONObject().put("format", "text/plain").put("formatted_body", "Alice"), "Alice")).isNull()
    }

    @Test
    fun `via servers are encoded as encodeURIComponent does`() {
        assertThat(PostFallback.postPermalink(bob.copy(via = listOf("example.org:8448", "ü.example")))).isEqualTo(
            "https://matrix.to/#/!originalroom:example.org/\$original:example.org?via=example.org%3A8448&via=%C3%BC.example",
        )
        assertThat(PostFallback.encodeUriComponent("a-_.!~*'()b c/")).isEqualTo("a-_.!~*'()b%20c%2F")
    }

    @Test
    fun `whitespace is trimmed as JavaScript trims it`() {
        assertThat(PostFallback.jsTrim("﻿  hi 　")).isEqualTo("hi")
        assertThat(PostFallback.jsTrim("\u001Chi")).isEqualTo("\u001Chi")
    }
}
