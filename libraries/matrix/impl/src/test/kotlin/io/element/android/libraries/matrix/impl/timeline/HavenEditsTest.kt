/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.timeline

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.impl.timeline.HavenEdits.SOCIAL_CHAT_KEY
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: edits keep Social's chat mark, as Haven Desktop's do, and add it to nothing else. */
@RunWith(RobolectricTestRunner::class)
class HavenEditsTest {
    private fun message(content: JSONObject, type: String = "m.room.message") = JSONObject()
        .put("type", type)
        .put("event_id", "\$original")
        .put("sender", "@alice:server")
        .put("content", content)
        .toString()

    private fun text(body: String, chat: Boolean) = JSONObject().put("msgtype", "m.text").put("body", body)
        .apply { if (chat) put(SOCIAL_CHAT_KEY, true) }

    private fun editOf(newContent: JSONObject) = JSONObject()
        .put("type", "m.room.message")
        .put("content", JSONObject().put("m.new_content", newContent))
        .toString()

    private val setBody: (JSONObject) -> Unit = { it.put("body", "edited") }

    @Test
    fun `an edit of a chat message keeps the mark in its new content and on the edit`() {
        val edit = HavenEdits.messageEdit("\$original", message(text("hi", chat = true)), null, null, setBody)!!

        assertThat(edit.opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        val newContent = edit.getJSONObject("m.new_content")
        assertThat(newContent.opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        assertThat(newContent.getString("body")).isEqualTo("edited")
        assertThat(edit.getString("body")).isEqualTo("* edited")
        assertThat(edit.getJSONObject("m.relates_to").getString("rel_type")).isEqualTo("m.replace")
        assertThat(edit.getJSONObject("m.relates_to").getString("event_id")).isEqualTo("\$original")
    }

    @Test
    fun `an edit of a message without the mark is left to the SDK`() {
        assertThat(HavenEdits.messageEdit("\$original", message(text("hi", chat = false)), null, null, setBody)).isNull()
    }

    @Test
    fun `the chat timeline's mark is never added to a message without it`() {
        val fromChat = JSONObject().put(SOCIAL_CHAT_KEY, true)
        assertThat(HavenEdits.messageEdit("\$original", message(text("hi", chat = false)), null, fromChat, setBody)).isNull()

        // With other extra content, that's sent but the mark still isn't
        val packs = JSONObject(fromChat.toString()).put("im.ponies.packs", "packs")
        val edit = HavenEdits.messageEdit("\$original", message(text("hi", chat = false)), null, packs, setBody)!!
        assertThat(edit.getJSONObject("m.new_content").opt("im.ponies.packs")).isEqualTo("packs")
        assertThat(edit.getJSONObject("m.new_content").has(SOCIAL_CHAT_KEY)).isFalse()
        assertThat(edit.has(SOCIAL_CHAT_KEY)).isFalse()
    }

    @Test
    fun `the latest edit decides whether a message is marked`() {
        val unmarkedNow = HavenEdits.messageEdit("\$original", message(text("hi", chat = true)), editOf(text("hi", chat = false)), null, setBody)
        assertThat(unmarkedNow).isNull()

        val markedNow = HavenEdits.messageEdit("\$original", message(text("hi", chat = false)), editOf(text("hi", chat = true)), null, setBody)!!
        assertThat(markedNow.opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        assertThat(markedNow.getJSONObject("m.new_content").opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
    }

    @Test
    fun `a chat message in a thread keeps the mark, but no extra content`() {
        val content = text("hi", chat = true)
            .put("m.relates_to", JSONObject().put("rel_type", "m.thread").put("event_id", "\$root"))
        val edit = HavenEdits.messageEdit("\$original", message(content), null, JSONObject().put("im.ponies.packs", "packs"), setBody)!!

        assertThat(edit.opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        val newContent = edit.getJSONObject("m.new_content")
        assertThat(newContent.opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        assertThat(newContent.has("im.ponies.packs")).isFalse()
        assertThat(newContent.has("m.relates_to")).isFalse()
    }

    @Test
    fun `a chat poll's edit keeps the mark, with the poll's event type`() {
        val type = "org.matrix.msc3381.poll.start"
        val poll = JSONObject().put(type, JSONObject().put("question", "q")).put(SOCIAL_CHAT_KEY, true)
        val newPoll = JSONObject().put(type, JSONObject().put("question", "new q"))

        val (eventType, edit) = HavenEdits.pollEdit("\$original", message(poll, type), null, newPoll)!!

        assertThat(eventType).isEqualTo(type)
        assertThat(edit.opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        assertThat(edit.getJSONObject("m.new_content").opt(SOCIAL_CHAT_KEY)).isEqualTo(true)
        assertThat(edit.getJSONObject("m.new_content").getJSONObject(type).getString("question")).isEqualTo("new q")
        assertThat(edit.getJSONObject("m.relates_to").getString("event_id")).isEqualTo("\$original")

        val unmarked = JSONObject().put(type, JSONObject().put("question", "q"))
        assertThat(HavenEdits.pollEdit("\$original", message(unmarked, type), null, newPoll)).isNull()
    }
}
