/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import org.json.JSONArray
import org.json.JSONObject

/**
 * How a repost, quote post or cross-posted reply sent as `m.room.message` reads in a client that knows nothing of
 * MSC4501: the same "🔁 reposted X's post:" and "⤵️ Reply to X's post:" header lines Haven's bridges put on theirs, so a
 * post looks the same in a room timeline whether Haven or a bridge made it. body/formatted_body carry that fuller
 * version, and MSC4501's social.body/social.formatted_body the post's own text alone, for a social client.
 *
 * A port of Haven Desktop's postFallback.ts (and the postBody.ts it reads through), kept identical to it and to the
 * bridges character for character: the Fediverse bridge finds a quote's own words by the "\n\n🔁 reposted " line in
 * body, so that line must stay as it is. Not for an MSC4501 social.post event.
 */
object PostFallback {
    const val REPOST_HEADER_EMOJI = "🔁"
    const val REPLY_HEADER_EMOJI = "⤵️"

    private const val HTML_FORMAT = "org.matrix.custom.html"
    private val MEDIA_MSGTYPES = setOf("m.image", "m.video", "m.audio", "m.file")

    /** What a repost's own content can be a copy of (content_inline): a text, emote, notice or media post. */
    private val INLINE_MSGTYPES = setOf("m.text", "m.emote", "m.notice") + MEDIA_MSGTYPES

    /** A copied post's fields that make up the post itself: its media, not who sent it or how. */
    private val INLINE_MEDIA_KEYS = listOf("url", "file", "info", "filename")

    /** The post a repost, quote or cross-posted reply is about: its relates_to block's fields. */
    data class RelatedPost(
        val eventId: String,
        val roomId: String,
        val sender: String,
        val displayname: String? = null,
        val via: List<String> = emptyList(),
        /** The related post's content, when the relation carries a copy of it. */
        val content: JSONObject? = null,
        /** Its author's MSC4589 formatted name as message HTML, matching [displayname] (see formattedNameMessageHtml). */
        val formattedDisplayName: String? = null,
    ) {
        companion object {
            /** From a relates_to block; null without the event, room and sender it needs. */
            fun of(block: JSONObject?): RelatedPost? {
                block ?: return null
                val eventId = block.opt("event_id") as? String
                val roomId = block.opt("room_id") as? String
                val sender = block.opt("sender") as? String
                if (eventId.isNullOrEmpty() || roomId.isNullOrEmpty() || sender.isNullOrEmpty()) return null
                val via = block.optJSONArray("via")?.let { array -> (0 until array.length()).map { array.opt(it).toString() } }.orEmpty()
                return RelatedPost(eventId, roomId, sender, block.opt("displayname") as? String, via, block.optJSONObject("content"))
            }
        }
    }

    /** MSC4501's social.body/social.formatted_body in place of body/formatted_body when present (Desktop's resolvePostBody). */
    fun resolvePostBody(content: JSONObject): JSONObject {
        val bodyOverride = content.opt(Msc4501.BODY) as? String
        val formattedOverride = content.opt(Msc4501.FORMATTED_BODY) as? String
        if (bodyOverride == null && formattedOverride == null) return content
        val resolved = JSONObject(content.toString())
        if (bodyOverride != null) resolved.put("body", bodyOverride)
        if (formattedOverride != null) {
            resolved.put("formatted_body", formattedOverride)
            resolved.put("format", HTML_FORMAT)
        } else {
            resolved.remove("formatted_body")
            resolved.remove("format")
        }
        return resolved
    }

    fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    /** A matrix.to link to the post, with its via servers: what a repost's body is, per MSC4501. */
    fun postPermalink(post: RelatedPost): String {
        val via = post.via.joinToString("&") { "via=" + encodeUriComponent(it) }
        return "https://matrix.to/#/${post.roomId}/${post.eventId}" + if (via.isNotEmpty()) "?$via" else ""
    }

    private fun authorName(post: RelatedPost): String = post.displayname?.takeIf { it.isNotEmpty() } ?: post.sender

    private fun authorHtml(post: RelatedPost): String {
        val name = post.formattedDisplayName?.takeIf { !post.displayname.isNullOrEmpty() && it.isNotEmpty() } ?: escapeHtml(authorName(post))
        return "<a href=\"https://matrix.to/#/${escapeHtml(post.sender)}\">$name</a>"
    }

    private fun postLinkHtml(post: RelatedPost): String = "<a href=\"${escapeHtml(postPermalink(post))}\">post</a>"

    /** Plain text as HTML, line breaks kept. */
    private fun textHtml(text: String): String = escapeHtml(text).replace("\n", "<br>")

    /** A post's own words, plain and as HTML ("" for none). */
    data class OwnText(val text: String, val html: String)

    /**
     * A post's own words: its social.body/social.formatted_body if it has them, else body/formatted_body. A media post's
     * body is only a caption when it differs from the file's name.
     */
    fun ownText(content: JSONObject?): OwnText {
        val resolved = resolvePostBody(content ?: JSONObject())
        var text = resolved.opt("body") as? String ?: ""
        if (jsString(resolved.opt("msgtype")) in MEDIA_MSGTYPES && content?.has(Msc4501.BODY) != true) {
            val filename = resolved.opt("filename") as? String
            if (filename == null || text == filename) text = ""
        }
        if (jsTrim(text).isEmpty()) return OwnText("", "")
        val formatted = resolved.opt("formatted_body") as? String
        val html = if (resolved.opt("format") == HTML_FORMAT && !formatted.isNullOrEmpty()) formatted else textHtml(text)
        return OwnText(text, html)
    }

    /** "> " before every line, plain text's blockquote. */
    private fun quoteLines(text: String): String = text.split("\n").joinToString("\n") { "> $it" }

    private val BARE_LINK = Regex("(https://matrix\\.to/#/|matrix:)[^$JS_WHITESPACE]*")

    /**
     * Whether a plain repost of [content] can be sent as a copy of it (content_inline), as the bridges send theirs, so a
     * client without MSC4501 shows its media too: a text or media post with words or media of its own, a quote post
     * included (its copy has its words and media but not its own relation).
     */
    fun canRepostInline(content: JSONObject?): Boolean {
        if (content == null || jsString(content.opt("msgtype")) !in INLINE_MSGTYPES) return false
        if (!content.has(Msc4501.RELATES_TO)) return true
        if (jsString(content.opt("msgtype")) in MEDIA_MSGTYPES) return true
        // A plain repost's body is only a link to what it reposted, not words of its own.
        val text = jsTrim(ownText(content).text)
        return text.isNotEmpty() && !BARE_LINK.matches(text)
    }

    /**
     * The content of a plain repost (no words of the reposter's own) of [post], without its relates_to block: a permalink
     * as body, and the header line and the post as formatted_body. [inline] makes it a copy of the post (its media
     * included, and its words as social.body), for a relation with content_inline; otherwise it has no words of its own
     * in a social client (empty social.body and social.formatted_body), the post being in the relation's content.
     */
    fun plainRepostContent(post: RelatedPost, inline: Boolean): JSONObject {
        val own = ownText(post.content)
        val permalink = postPermalink(post)
        val msgtype = jsString(post.content?.opt("msgtype"))
        val content = JSONObject()
            .put("msgtype", if (inline && msgtype in MEDIA_MSGTYPES) msgtype else "m.text")
            .put("body", permalink)
            .put("format", HTML_FORMAT)
            .put(
                "formatted_body",
                "<p>$REPOST_HEADER_EMOJI reposted ${authorHtml(post)}'s ${postLinkHtml(post)}:</p>" +
                    if (own.html.isNotEmpty()) "<blockquote>${own.html}</blockquote>" else "",
            )
        // The post's page on its own site (a bridged post's original), kept as the bridges keep it.
        (post.content?.opt("external_url") as? String)?.let { content.put("external_url", it) }
        if (inline) {
            if (msgtype in MEDIA_MSGTYPES) {
                for (key in INLINE_MEDIA_KEYS) {
                    if (post.content?.has(key) == true) content.put(key, post.content.opt(key))
                }
                // The file's name, now that body is the permalink.
                if (!content.has("filename")) (post.content?.opt("body") as? String)?.let { content.put("filename", it) }
            }
            if (own.text.isNotEmpty()) {
                content.put(Msc4501.BODY, own.text)
                content.put(Msc4501.FORMATTED_BODY, own.html)
            }
        } else {
            content.put(Msc4501.BODY, "")
            content.put(Msc4501.FORMATTED_BODY, "")
        }
        return content
    }

    /**
     * Puts a quote post's "🔁 reposted X's post:" lines after its own words in [content]'s body/formatted_body, keeping
     * its own words as social.body/social.formatted_body. Content without words of its own (media alone) is left as it is.
     */
    fun addQuoteFallback(content: JSONObject, post: RelatedPost) {
        val own = ownText(content)
        if (own.text.isEmpty()) return
        val quoted = ownText(post.content)
        val permalink = postPermalink(post)
        content.put(Msc4501.BODY, own.text)
        content.put(Msc4501.FORMATTED_BODY, own.html)
        content.put(
            "body",
            "${own.text}\n\n$REPOST_HEADER_EMOJI reposted ${authorName(post)}'s post:" +
                (if (quoted.text.isNotEmpty()) "\n${quoteLines(quoted.text)}" else "") +
                "\n$permalink",
        )
        content.put("format", HTML_FORMAT)
        content.put(
            "formatted_body",
            own.html +
                "<p>$REPOST_HEADER_EMOJI reposted ${authorHtml(post)}'s ${postLinkHtml(post)}:</p>" +
                if (quoted.html.isNotEmpty()) "<blockquote>${quoted.html}</blockquote>" else "",
        )
    }

    /**
     * Puts a cross-posted reply's "⤵️ Reply to X's post:" line before its own words in [content]'s body/formatted_body,
     * and a link to the post after them in body, keeping its own words as social.body/social.formatted_body. Content
     * without words of its own is left as it is.
     */
    fun addReplyFallback(content: JSONObject, post: RelatedPost) {
        val own = ownText(content)
        if (own.text.isEmpty()) return
        content.put(Msc4501.BODY, own.text)
        content.put(Msc4501.FORMATTED_BODY, own.html)
        content.put("body", "$REPLY_HEADER_EMOJI Reply to ${authorName(post)}'s post:\n\n${own.text}\n\n${postPermalink(post)}")
        content.put("format", HTML_FORMAT)
        content.put("formatted_body", "<p>$REPLY_HEADER_EMOJI Reply to ${authorHtml(post)}'s ${postLinkHtml(post)}:</p>" + own.html)
    }

    /**
     * An MSC4501 relates_to block, its fields in Desktop's order: rel_type, event_id, room_id, via (when there are any),
     * sender, displayname (when set), then content_inline or the post's [content].
     */
    fun relatesTo(relType: String, post: RelatedPost, inline: Boolean = false, content: JSONObject? = post.content): JSONObject {
        val block = JSONObject()
            .put("rel_type", relType)
            .put("event_id", post.eventId)
            .put("room_id", post.roomId)
        if (post.via.isNotEmpty()) block.put("via", JSONArray(post.via))
        block.put("sender", post.sender)
        post.displayname?.takeIf { it.isNotEmpty() }?.let { block.put("displayname", it) }
        if (inline) block.put("content_inline", true) else content?.let { block.put("content", it) }
        return block
    }

    // JavaScript's String(value) for the values a msgtype can be.
    private fun jsString(value: Any?): String = when (value) {
        null -> "undefined"
        JSONObject.NULL -> "null"
        else -> value.toString()
    }

    // JavaScript's whitespace (String.prototype.trim, \s), which isn't Kotlin's.
    private const val JS_WHITESPACE = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    private val JS_WHITESPACE_CHARS = Regex("[$JS_WHITESPACE]")

    fun jsTrim(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && JS_WHITESPACE_CHARS.matches(text[start].toString())) start++
        while (end > start && JS_WHITESPACE_CHARS.matches(text[end - 1].toString())) end--
        return text.substring(start, end)
    }

    /** JavaScript's encodeURIComponent. */
    fun encodeUriComponent(text: String): String {
        val unreserved = "-_.!~*'()"
        val out = StringBuilder()
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val ch = c.toChar()
            if (c < 0x80 && (ch.isLetterOrDigit() || ch in unreserved)) out.append(ch) else out.append('%').append("%02X".format(c))
        }
        return out.toString()
    }
}
