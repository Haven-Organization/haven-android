/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.timeline

import org.json.JSONObject

/**
 * Haven: edits sent as raw content, for what the SDK's edits can't carry.
 *
 * A message marked as sent to a profile or group's Social chat keeps the mark on every edit, as Haven Desktop's do: in
 * its `m.new_content` (Haven reads the latest edit's content to tell chat from posts) and on the edit itself (bridges
 * read the edit event). A message without the mark gets none, whichever timeline it's edited from.
 */
internal object HavenEdits {
    /** Social's chat mark (SocialChat.CHAT_KEY). */
    const val SOCIAL_CHAT_KEY = "software.haven.social.chat"

    const val MESSAGE_TYPE = "m.room.message"
    private val POLL_START_TYPES = setOf("org.matrix.msc3381.poll.start", "m.poll.start")

    /**
     * The content of an edit of the `m.room.message` [eventId], or null for the SDK to edit it: nothing to add, or not a
     * message. [change] makes the new content from the message's current one (its latest edit's, else its own).
     * [extra] (fields to add, such as emoji packs) is left out in a thread; the chat mark in it is never used, as only
     * the message's own decides.
     */
    fun messageEdit(
        eventId: String,
        originalJson: String?,
        latestEditJson: String?,
        extra: JSONObject?,
        change: (JSONObject) -> Unit,
    ): JSONObject? {
        val original = originalJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (original.optString("type") != MESSAGE_TYPE) return null
        val originalContent = original.optJSONObject("content") ?: return null
        val inThread = originalContent.optJSONObject("m.relates_to")?.optString("rel_type") == "m.thread"
        val current = currentContent(originalContent, latestEditJson)
        val isChat = current.opt(SOCIAL_CHAT_KEY) == true
        val added = JSONObject(extra?.takeIf { !inThread }?.toString() ?: "{}")
        added.remove(SOCIAL_CHAT_KEY)
        if (isChat) added.put(SOCIAL_CHAT_KEY, true)
        if (added.length() == 0) return null

        val newContent = JSONObject(current.toString())
        newContent.remove("m.relates_to")
        newContent.remove("m.new_content")
        change(newContent)
        added.keys().forEach { key -> newContent.put(key, added.get(key)) }
        // The fallback for clients without edits: the new text with a "*", mentioning no one anew
        val edit = JSONObject(newContent.toString())
        added.keys().forEach { key -> edit.remove(key) }
        edit.put("body", "* " + newContent.optString("body"))
        newContent.optString("formatted_body").takeIf { it.isNotEmpty() }?.let { edit.put("formatted_body", "* $it") }
        edit.put("m.mentions", JSONObject())
        if (isChat) edit.put(SOCIAL_CHAT_KEY, true)
        edit.put("m.new_content", newContent)
        edit.put("m.relates_to", replaces(eventId))
        return edit
    }

    /**
     * The content of an edit of the poll [eventId] to [pollContent] (its new poll start content, as the SDK's), sent
     * with the poll's event type, or null for the SDK to edit it: a poll without the chat mark.
     */
    fun pollEdit(
        eventId: String,
        originalJson: String?,
        latestEditJson: String?,
        pollContent: JSONObject,
    ): Pair<String, JSONObject>? {
        val original = originalJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val type = original.optString("type").takeIf { it in POLL_START_TYPES } ?: return null
        val originalContent = original.optJSONObject("content") ?: return null
        if (currentContent(originalContent, latestEditJson).opt(SOCIAL_CHAT_KEY) != true) return null
        val newContent = JSONObject(pollContent.toString()).put(SOCIAL_CHAT_KEY, true)
        val edit = JSONObject()
            .put(SOCIAL_CHAT_KEY, true)
            .put("m.new_content", newContent)
            .put("m.relates_to", replaces(eventId))
        return type to edit
    }

    private fun currentContent(originalContent: JSONObject, latestEditJson: String?): JSONObject =
        latestEditJson
            ?.let { runCatching { JSONObject(it).optJSONObject("content")?.optJSONObject("m.new_content") }.getOrNull() }
            ?: originalContent

    private fun replaces(eventId: String) = JSONObject().put("rel_type", "m.replace").put("event_id", eventId)
}
