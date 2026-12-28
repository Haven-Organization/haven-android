/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.msc

import org.json.JSONObject

/**
 * Builds the event contents Haven sends, following MSC4501 and matching Haven Desktop.
 *
 * Posts are sent as `m.room.message` (MSC4501 phase 1, Haven Desktop's default), so every Matrix client can read them.
 */
object SocialContentBuilder {
    /** MSC4501 phase 1: post as `m.room.message`. */
    const val POST_EVENT_TYPE = "m.room.message"

    /** A text post; [html] its formatting and custom emoji, when it has any. */
    fun post(body: String, html: String? = null): JSONObject = JSONObject()
        .put("msgtype", "m.text")
        .put("body", body)
        .apply { if (html != null) put("format", "org.matrix.custom.html").put("formatted_body", html) }

    /** A reply: an `m.thread` relation to the thread root, with `m.in_reply_to` the post being replied to (MSC4501 "Posts"). */
    fun reply(body: String, threadRootId: String, parentId: String): JSONObject = post(body)
        .put(
            "m.relates_to",
            JSONObject()
                .put("rel_type", "m.thread")
                .put("event_id", threadRootId)
                .put("is_falling_back", false)
                .put("m.in_reply_to", JSONObject().put("event_id", parentId)),
        )

    /** An `m.reaction` annotation: 👍 is a like (MSC4501 "Liking"), 🔁 counts a repost (MSC4501 "Repost counts"). */
    fun reaction(eventId: String, key: String, shortcode: String? = null): JSONObject = JSONObject()
        .put(
            "m.relates_to",
            JSONObject()
                .put("rel_type", "m.annotation")
                .put("event_id", eventId)
                .put("key", key),
        )
        // Haven: a custom emoji's shortcode (MSC4027), like Element sends it
        .let { io.element.android.libraries.emoji.api.imagepacks.ReactionShortcode.addTo(it, shortcode) }
}
