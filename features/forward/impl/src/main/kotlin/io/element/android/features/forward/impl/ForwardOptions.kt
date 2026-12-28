/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.forward.impl

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.CreateTimelineParams
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import timber.log.Timber

/**
 * Haven: a message being forwarded, for the Forward screen's options, like Haven Desktop's Forward dialog: "Body" and
 * "Image"/"Video"/... (only for a file with a caption: either can be left out, not both) and "Other" (its extra data,
 * such as a Social post's relation; left out unless ticked).
 */
data class ForwardContent(val type: String, val content: JSONObject) {
    val msgtype: String? = content.optString("msgtype").takeIf { it.isNotEmpty() }

    /** Only a file with a genuine caption (a filename other than its body) has a body and a file to choose between. */
    val hasAttachmentChoice: Boolean = msgtype in ATTACHMENT_MSGTYPES &&
        content.optString("filename").let { it.isNotEmpty() && it != content.optString("body") }

    /** The keys that are neither its body nor its file. Only plain messages have any: others need all their content. */
    val extraKeys: List<String> = if (type != "m.room.message" || msgtype !in PLAIN_MSGTYPES) {
        emptyList()
    } else {
        content.keys().asSequence().filter { it !in BODY_KEYS && it !in ATTACHMENT_KEYS }.toList()
    }

    val hasOptions get() = hasAttachmentChoice || extraKeys.isNotEmpty()

    /** The content to send with these choices. */
    fun chosen(includeBody: Boolean, includeAttachment: Boolean, includeOther: Boolean): JSONObject {
        val result = JSONObject(content.toString())
        if (hasAttachmentChoice && !includeAttachment) {
            // Body only: a plain text message
            listOf("msgtype", "url", "file", "info", "filename", "thumbnail_url", "thumbnail_file").forEach(result::remove)
            result.put("msgtype", "m.text")
        } else if (hasAttachmentChoice && !includeBody) {
            // File only: the body still holds something for clients that don't know the filename field
            val filename = result.optString("filename").ifEmpty { result.optString("body") }
            listOf("formatted_body", "format", "filename").forEach(result::remove)
            result.put("body", filename)
        }
        if (!includeOther) extraKeys.forEach(result::remove)
        return result
    }

    companion object {
        private val ATTACHMENT_MSGTYPES = setOf("m.image", "m.file", "m.audio", "m.video")
        private val PLAIN_MSGTYPES = setOf("m.text", "m.notice", "m.emote", "m.image", "m.video", "m.audio", "m.file")
        private val BODY_KEYS = setOf("body", "format", "formatted_body", "m.mentions", "m.text", "org.matrix.msc1767.text")
        private val ATTACHMENT_KEYS = setOf(
            "msgtype", "url", "file", "info", "filename", "m.file", "org.matrix.msc1767.file", "org.matrix.msc1767.image",
            "org.matrix.msc1767.video", "org.matrix.msc1767.audio", "org.matrix.msc3245.voice", "io.element.voice",
        )

        /** What's never forwarded: its relations (a reply, an edit, a thread), and a Social chat mark. */
        private val DROPPED_KEYS = listOf("m.relates_to", "m.new_content", "software.haven.social.chat")

        /** [eventJson]'s content, as edited by [editJson] if it was. */
        fun of(eventJson: JSONObject, editJson: JSONObject?): ForwardContent? {
            val type = eventJson.optString("type").ifEmpty { return null }
            val content = editJson?.optJSONObject("content")?.optJSONObject("m.new_content")
                ?: eventJson.optJSONObject("content")
                ?: return null
            val copy = JSONObject(content.toString())
            DROPPED_KEYS.forEach(copy::remove)
            return ForwardContent(type, copy)
        }
    }
}

/** Haven: reads a message's content for the Forward screen's options, and sends the chosen content. */
interface ForwardContentStore {
    suspend fun load(eventId: EventId): ForwardContent?
    suspend fun send(roomIds: List<RoomId>, type: String, content: JSONObject): Result<Unit>
}

@ContributesBinding(RoomScope::class)
@Inject
class DefaultForwardContentStore(
    private val room: JoinedRoom,
    private val matrixClient: MatrixClient,
) : ForwardContentStore {
    override suspend fun load(eventId: EventId): ForwardContent? {
        val timeline = room.createTimeline(CreateTimelineParams.Focused(eventId)).getOrNull() ?: return null
        return try {
            val item = withTimeoutOrNull(5_000) {
                timeline.timelineItems.first { items -> items.any { (it as? MatrixTimelineItem.Event)?.eventId == eventId } }
            }?.firstNotNullOfOrNull { (it as? MatrixTimelineItem.Event)?.takeIf { event -> event.eventId == eventId } }
                ?: return null
            val debugInfo = runCatching { item.event.timelineItemDebugInfoProvider() }.getOrNull() ?: return null
            val json = debugInfo.originalJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            ForwardContent.of(json, debugInfo.latestEditedJson?.let { runCatching { JSONObject(it) }.getOrNull() })
        } finally {
            runCatching { timeline.close() }
        }
    }

    override suspend fun send(roomIds: List<RoomId>, type: String, content: JSONObject): Result<Unit> = runCatching {
        roomIds.forEach { roomId ->
            val target = matrixClient.getJoinedRoom(roomId) ?: error("Not in $roomId")
            try {
                target.sendRaw(type, content.toString()).getOrThrow()
            } finally {
                target.destroy()
            }
        }
    }.onFailure { Timber.e(it, "Couldn't forward the chosen content") }
}
