/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import io.element.android.features.social.api.SocialSettings
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import io.element.android.libraries.matrix.api.timeline.Timeline
import io.element.android.libraries.mediaupload.api.MediaOptimizationConfigProviderFactory
import io.element.android.libraries.mediaupload.api.MediaSenderRoomTimelineFactory
import io.element.android.libraries.mediaupload.api.MediaUploadInfo
import org.json.JSONObject
import android.net.Uri
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.impl.msc.Msc4501
import io.element.android.features.social.impl.msc.PostFallback
import io.element.android.features.social.impl.msc.SocialChat
import io.element.android.features.social.impl.msc.SocialPostParser
import io.element.android.features.social.impl.msc.SocialContentBuilder
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.timeline.item.event.EventOrTransactionId
import io.element.android.libraries.emoji.api.imagepacks.ImagePackService
import io.element.android.libraries.emoji.api.imagepacks.ReactionShortcode
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.time.Duration.Companion.seconds

class SocialActionException(message: String) : Exception(message)

/** A file picked in the post composer (one per post, like Haven Desktop). */
data class PostAttachment(val uri: android.net.Uri, val mimeType: String)

/** Liking, reacting or replying to a post in a room the user doesn't follow: they need to follow (join) it first. */
class FollowRequiredException(val roomId: RoomId, val eventId: String?, val via: List<String>) : Exception("Follow to interact")

/** Sends posts and interactions, following MSC4501 and matching Haven Desktop. */
@SingleIn(SessionScope::class)
@Inject
class SocialActions(
    private val matrixClient: MatrixClient,
    private val repository: SocialRepository,
    private val timelineStore: SocialTimelineStore,
    private val http: SocialHttpApi,
    private val mediaSenderFactory: MediaSenderRoomTimelineFactory,
    private val mediaOptimizationConfigProviderFactory: MediaOptimizationConfigProviderFactory,
    private val socialSettings: SocialSettings,
    // Haven: replies a bridge sent for the user are edited and deleted through the bridge
    private val bridgePosts: io.element.android.features.messages.impl.haven.HavenBridgePosts,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
    // Where an attachment's pre-processed files go, deleted once it's sent
    private val outgoingFiles: io.element.android.libraries.androidutils.file.OutgoingFiles,
    // Haven: custom emoji reactions' shortcodes
    private val imagePackService: ImagePackService,
) {
    /** Haven Desktop's "Cross-post replies to your profile" setting (on by default), shared with it ([SocialSettings]). */
    var crossPostReplies: Boolean
        get() = socialSettings.crossPostReplies.value
        set(value) {
            sessionScope.launch { socialSettings.setCrossPostReplies(value) }
        }

    suspend fun post(roomId: RoomId, body: String): Result<Unit> = runCatching {
        val room = timelineStore.joinedRoom(roomId) ?: throw SocialActionException("Not a member of this room")
        room.sendRaw(SocialContentBuilder.POST_EVENT_TYPE, SocialContentBuilder.post(body).toString()).getOrThrow()
    }

    /** Replies in [parent]'s thread, then cross-posts the reply to the user's own profile (MSC4501 "Cross-posted reply"). */
    suspend fun reply(parent: FeedPost, body: String): Result<Unit> = runCatching {
        val parentId = parent.eventId ?: throw SocialActionException("Post not sent yet")
        val rootId = parent.post.threadRootId ?: parentId.value
        val room = timelineStore.joinedRoom(parent.roomId) ?: throw followRequired(parent)
        room.sendRaw(SocialContentBuilder.POST_EVENT_TYPE, SocialContentBuilder.reply(body, rootId, parentId.value).toString()).getOrThrow()
        crossPostReply(parent, body)
    }

    /** MSC4501 "Cross-posted reply": best effort, never fails the reply itself (already sent). */
    suspend fun crossPostReply(parent: FeedPost, body: String, html: String? = null) {
        val profileRoomId = (repository.ownProfile.value as? OwnProfileState.Linked)?.link?.roomId
        if (crossPostReplies && profileRoomId != null && profileRoomId != parent.roomId) {
            runCatching {
                val profileRoom = timelineStore.joinedRoom(profileRoomId) ?: return@runCatching
                val related = reference(parent)
                // As Haven Desktop's crossPostReplyToProfile: with a "⤵️ Reply to X's post:" line for clients without MSC4501
                val content = textContent(body, html)
                PostFallback.addReplyFallback(content, related)
                content.put(Msc4501.RELATES_TO, PostFallback.relatesTo(Msc4501.REL_TYPE_REPLY, related))
                profileRoom.sendRaw(SocialContentBuilder.POST_EVENT_TYPE, content.toString()).getOrThrow()
            }.onFailure { Timber.w(it, "Couldn't cross-post reply to profile") }
        }
    }



    /**
     * A quote post from the post composer, to [roomId] (picked in it, like a new post's room: the user's profile or a
     * group). With an attachment, the media message is built here (it has to carry MSC4501's `relates_to` too), which
     * needs a plain upload: only possible in unencrypted rooms.
     */
    suspend fun publishQuote(original: FeedPost, markdown: String, html: String?, attachment: PostAttachment?, roomId: RoomId): Result<Unit> {
        if (attachment == null) return quotePost(original, markdown, targetRoomId = roomId, html = html)
        val related = runCatching { reference(original) }.getOrElse { return Result.failure(it) }
        return runCatching {
            val room = timelineStore.joinedRoom(roomId) ?: throw SocialActionException("Not a member of this room")
            if (room.info().isEncrypted != false) {
                throw SocialActionException("Attachments on quote posts aren't supported in encrypted rooms yet")
            }
            val sender = mediaSenderFactory.create(matrixClient, room, Timeline.Mode.Live)
            val files = outgoingFiles.newDirectory()
            try {
                val config = mediaOptimizationConfigProviderFactory.create(matrixClient).get()
                val info = sender.preProcessMedia(attachment.uri, attachment.mimeType, files, config).getOrThrow()
                val content = uploadedMediaContent(info, markdown, html)
                content.put(Msc4501.RELATES_TO, PostFallback.relatesTo(Msc4501.REL_TYPE_REPOST, related))
                PostFallback.addQuoteFallback(content, related)
                room.sendRaw(SocialContentBuilder.POST_EVENT_TYPE, content.toString()).getOrThrow()
            } finally {
                files.delete()
            }
            sendRepostReaction(original)
        }
    }


    /** A media message's content for pre-processed media, uploaded unencrypted (see [publishQuote]). */
    private suspend fun uploadedMediaContent(info: MediaUploadInfo, caption: String, captionHtml: String?): JSONObject {
        suspend fun upload(file: java.io.File, mimeType: String?): String =
            matrixClient.uploadMedia(mimeType ?: "application/octet-stream", file.readBytes()).getOrThrow()
        val infoJson = JSONObject()
        val (msgtype, mimeType) = when (info) {
            is MediaUploadInfo.Image -> {
                infoJson.putOpt("w", info.imageInfo.width).putOpt("h", info.imageInfo.height).putOpt("size", info.imageInfo.size)
                    .putOpt("blurhash", info.imageInfo.blurhash)
                info.thumbnailFile?.let { thumb ->
                    infoJson.put("thumbnail_url", upload(thumb, info.imageInfo.thumbnailInfo?.mimetype ?: "image/jpeg"))
                    info.imageInfo.thumbnailInfo?.let { t ->
                        infoJson.put("thumbnail_info", JSONObject().putOpt("w", t.width).putOpt("h", t.height).putOpt("size", t.size).putOpt("mimetype", t.mimetype))
                    }
                }
                "m.image" to info.imageInfo.mimetype
            }
            is MediaUploadInfo.Video -> {
                infoJson.putOpt("w", info.videoInfo.width).putOpt("h", info.videoInfo.height).putOpt("size", info.videoInfo.size)
                    .putOpt("duration", info.videoInfo.duration?.inWholeMilliseconds).putOpt("blurhash", info.videoInfo.blurhash)
                info.thumbnailFile?.let { thumb ->
                    infoJson.put("thumbnail_url", upload(thumb, info.videoInfo.thumbnailInfo?.mimetype ?: "image/jpeg"))
                    info.videoInfo.thumbnailInfo?.let { t ->
                        infoJson.put("thumbnail_info", JSONObject().putOpt("w", t.width).putOpt("h", t.height).putOpt("size", t.size).putOpt("mimetype", t.mimetype))
                    }
                }
                "m.video" to info.videoInfo.mimetype
            }
            is MediaUploadInfo.Audio -> {
                infoJson.putOpt("size", info.audioInfo.size).putOpt("duration", info.audioInfo.duration?.inWholeMilliseconds)
                "m.audio" to info.audioInfo.mimetype
            }
            is MediaUploadInfo.VoiceMessage -> {
                infoJson.putOpt("size", info.audioInfo.size).putOpt("duration", info.audioInfo.duration?.inWholeMilliseconds)
                "m.audio" to info.audioInfo.mimetype
            }
            is MediaUploadInfo.AnyFile -> {
                infoJson.putOpt("size", info.fileInfo.size)
                "m.file" to info.fileInfo.mimetype
            }
        }
        mimeType?.let { infoJson.put("mimetype", it) }
        val filename = info.file.name
        return JSONObject()
            .put("msgtype", msgtype)
            .put("body", caption.trim().ifEmpty { filename })
            .put("filename", filename)
            .put("url", upload(info.file, mimeType))
            .put("info", infoJson)
            .apply {
                // The caption's formatting and custom emoji
                if (caption.isNotBlank() && captionHtml != null) put("format", "org.matrix.custom.html").put("formatted_body", captionHtml)
            }
    }

    /** Likes and reposts shown before the server confirms them. */
    val optimistic = OptimisticPosts()

    /** Reposts [original] to the user's own profile, and counts it with a 🔁 reaction (MSC4501 "Repost counts"). */
    suspend fun repost(original: FeedPost): Result<Unit> = runCatching {
        val profileRoom = timelineStore.joinedRoom(ownProfileRoomId()) ?: throw SocialActionException("Your profile room isn't joined")
        profileRoom.sendRaw(SocialContentBuilder.POST_EVENT_TYPE, plainRepost(reference(original)).toString()).getOrThrow()
        sendRepostReaction(original)
    }

    /**
     * A plain repost's content, as Haven Desktop's sendRepost (and the bridges) send it: a copy of the post where it can be
     * one (content_inline), so a client without MSC4501 shows its media too, under a "🔁 reposted X's post:" line.
     */
    private fun plainRepost(related: PostFallback.RelatedPost): JSONObject {
        val inline = PostFallback.canRepostInline(related.content)
        return PostFallback.plainRepostContent(related, inline)
            .put(Msc4501.RELATES_TO, PostFallback.relatesTo(Msc4501.REL_TYPE_REPOST, related, inline = inline))
    }

    /** A text post's content before its fallback, as Haven Desktop builds it. */
    private fun textContent(body: String, html: String?): JSONObject = JSONObject()
        .put("body", body)
        .put("msgtype", "m.text")
        .apply { if (!html.isNullOrEmpty()) put("format", "org.matrix.custom.html").put("formatted_body", html) else put("format", "plain") }

    /** A quote post: [commentary] plus the embedded original, posted to [targetRoomId] (the user's profile by default). */
    suspend fun quotePost(original: FeedPost, commentary: String, targetRoomId: RoomId? = null, html: String? = null): Result<Unit> = runCatching {
        val roomId = targetRoomId ?: ownProfileRoomId()
        val room = timelineStore.joinedRoom(roomId) ?: throw SocialActionException("Not a member of this room")
        val related = reference(original)
        // No words of the user's own, or only a link to the post: a plain repost (as Haven Desktop's sendRepost)
        val trimmed = PostFallback.jsTrim(commentary)
        val content = if (trimmed.isEmpty() || SocialPostParser.parsePermalink(trimmed)?.second == related.eventId) {
            plainRepost(related)
        } else {
            textContent(commentary, html).apply {
                put(Msc4501.RELATES_TO, PostFallback.relatesTo(Msc4501.REL_TYPE_REPOST, related))
                PostFallback.addQuoteFallback(this, related)
            }
        }
        room.sendRaw(SocialContentBuilder.POST_EVENT_TYPE, content.toString()).getOrThrow()
        sendRepostReaction(original)
    }

    /**
     * Edits [post] (one the SDK can't edit: sent with MSC4501's own event type) to [text]: an `m.replace` of the same
     * event type, whose `m.new_content` is the post's content with the new text, keeping the rest (its msgtype, what it
     * quotes or reposts).
     */
    suspend fun editPost(post: FeedPost, text: String, html: String? = null): Result<Unit> = runCatching {
        val eventId = post.eventId ?: throw SocialActionException("This post isn't sent yet")
        if (post.isBridgedOwn) {
            // Its bridge edits it, there and on its network
            bridgePosts.edit(post.roomId, eventId, PostFallback.jsTrim(text), html).getOrThrow()
            return@runCatching
        }
        val room = timelineStore.joinedRoom(post.roomId) ?: throw followRequired(post)
        val original = post.contentJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject().put("msgtype", "m.text")
        // As Haven Desktop's buildEditedContent: the text is rebuilt (a media post keeps its file, its name the body
        // without a caption), the rest kept; a quote post's or cross-posted reply's fallback is made again from it.
        val newContent = JSONObject(original.toString())
        EDIT_TEXT_KEYS.forEach { newContent.remove(it) }
        val msgtype = newContent.opt("msgtype") as? String
        val caption = PostFallback.jsTrim(text)
        if (msgtype in EDIT_MEDIA_MSGTYPES && caption.isEmpty()) {
            newContent.put("body", (original.opt("filename") as? String) ?: (original.opt("body") as? String).orEmpty())
        } else {
            newContent.put("body", caption)
            if (html != null) newContent.put("format", "org.matrix.custom.html").put("formatted_body", html)
        }
        if (!newContent.has("msgtype")) newContent.put("msgtype", "m.text")
        original.optJSONObject("m.mentions")?.let { newContent.put("m.mentions", it) }
        val relation = newContent.optJSONObject(Msc4501.RELATES_TO)
        val related = PostFallback.RelatedPost.of(relation)
        if (post.post.eventType == SocialContentBuilder.POST_EVENT_TYPE && related != null) {
            when (relation?.optString("rel_type")) {
                Msc4501.REL_TYPE_REPOST -> PostFallback.addQuoteFallback(newContent, related)
                Msc4501.REL_TYPE_REPLY -> PostFallback.addReplyFallback(newContent, related)
            }
        }
        // Desktop's makeEditContent: its m.mentions only those the edit newly mentions (none: they're kept as they were)
        val edit = JSONObject()
            .put("msgtype", newContent.optString("msgtype"))
            .put("body", "* " + newContent.optString("body"))
            .apply {
                (newContent.opt("formatted_body") as? String)?.takeIf { it.isNotEmpty() }?.let {
                    put("format", "org.matrix.custom.html").put("formatted_body", "* $it")
                }
            }
            .put("m.mentions", JSONObject())
            .put("m.new_content", newContent)
            .put("m.relates_to", JSONObject().put("rel_type", "m.replace").put("event_id", eventId.value))
        // As Desktop's edits: a message marked as chat keeps the mark, in its new content and on the edit (for bridges)
        if (SocialChat.isChatMarked(original)) {
            newContent.put(SocialChat.CHAT_KEY, true)
            edit.put(SocialChat.CHAT_KEY, true)
        }
        room.sendRaw(post.post.eventType, edit.toString()).getOrThrow()
    }

    /** Likes or unlikes a post: a 👍 reaction (MSC4501 "Liking"). */
    suspend fun toggleLike(post: FeedPost): Result<Unit> = toggleReaction(post, Msc4501.LIKE_KEY)

    /**
     * Adds the user's [key] reaction to [post], or removes it if they already reacted with it. Done on the room directly
     * (the SDK's toggle only works for events loaded in an open timeline, and the feed doesn't keep one per room): the
     * user's existing reactions are looked up on the server, so it's right whatever the feed has loaded.
     */
    suspend fun toggleReaction(post: FeedPost, key: String, shortcode: String? = null): Result<Unit> = runCatching {
        val eventId = post.eventId
        // Haven: a custom emoji's shortcode, sent with it: the pill's, else the post's existing reactions', else its pack's
        val emojiShortcode = if (key.startsWith("mxc://")) {
            shortcode ?: post.reactions.firstOrNull { it.key == key }?.shortcode
                ?: withTimeoutOrNull(3.seconds) { runCatching { imagePackService.emoticonForUrl(post.roomId, key)?.shortcode }.getOrNull() }
        } else {
            null
        }
        if (eventId == null) {
            // Not sent yet: only its timeline knows it.
            val timeline = timelineStore.timeline(post.roomId) ?: throw followRequired(post)
            val extraContent = ReactionShortcode.withColons(emojiShortcode)?.let { ReactionShortcode.addTo(JSONObject(), it).toString() }
            timeline.toggleReaction(key, post.eventOrTransactionId(), extraContent).getOrThrow()
            return@runCatching
        }
        val room = timelineStore.joinedRoom(post.roomId) ?: throw followRequired(post)
        val mine = ownReactions(post.roomId, eventId.value, key)
        if (mine.isEmpty()) {
            room.sendRaw("m.reaction", SocialContentBuilder.reaction(eventId.value, key, emojiShortcode).toString()).getOrThrow()
        } else {
            mine.forEach { http.redact(post.roomId.value, it).getOrThrow() }
        }
    }

    /** The user's own [key] reactions to [eventId] (any variation selector), from the server. */
    private suspend fun ownReactions(roomId: RoomId, eventId: String, key: String): List<String> {
        val me = matrixClient.sessionId.value
        val wanted = key.replace("\uFE0F", "")
        val found = mutableListOf<String>()
        var from: String? = null
        repeat(MAX_RELATION_PAGES) {
            val page = http.relations(roomId.value, eventId, "m.annotation", from).getOrThrow()
            val chunk = page.optJSONArray("chunk")
            for (i in 0 until (chunk?.length() ?: 0)) {
                val event = chunk?.optJSONObject(i) ?: continue
                if (event.optString("type") != "m.reaction" || event.optString("sender") != me) continue
                val reactionKey = event.optJSONObject("content")?.optJSONObject("m.relates_to")?.optString("key") ?: continue
                if (reactionKey.replace("\uFE0F", "") == wanted) found += event.optString("event_id")
            }
            from = page.optString("next_batch").takeIf { it.isNotEmpty() } ?: return found
        }
        return found
    }

    suspend fun delete(post: FeedPost): Result<Unit> = runCatching {
        val eventId = post.eventId
        if (eventId != null && post.isBridgedOwn) {
            // Its bridge deletes it, on its network and in Matrix
            bridgePosts.delete(post.roomId, eventId).getOrThrow()
        } else if (eventId != null) {
            if (timelineStore.joinedRoom(post.roomId) == null) throw SocialActionException("Not a member of this room")
            http.redact(post.roomId.value, eventId.value).getOrThrow()
        } else {
            // Not sent yet: cancelled through its timeline.
            val timeline = timelineStore.timeline(post.roomId) ?: throw SocialActionException("Not a member of this room")
            timeline.redactEvent(post.eventOrTransactionId(), reason = null).getOrThrow()
        }
    }

    private suspend fun sendRepostReaction(original: FeedPost) {
        // Only possible where the user can react in the original's room; otherwise the count just isn't incremented.
        val eventId = original.eventId ?: return
        val room = timelineStore.joinedRoom(original.roomId) ?: return
        room.sendRaw("m.reaction", SocialContentBuilder.reaction(eventId.value, Msc4501.REPOST_KEY).toString())
            .onFailure { Timber.w(it, "Couldn't send repost count reaction") }
    }

    private fun ownProfileRoomId(): RoomId = when (val state = repository.ownProfile.value) {
        is OwnProfileState.Linked -> state.link.roomId
        OwnProfileState.Loading -> throw SocialActionException("Still loading your profile")
        else -> throw SocialActionException("Create a profile first")
    }

    private suspend fun permalinkFor(post: FeedPost): String? {
        val eventId = post.eventId ?: return null
        val room = timelineStore.joinedRoom(post.roomId)
        room?.getPermalinkFor(eventId)?.getOrNull()?.let { return it }
        // Not followed (peeked): build the matrix.to link ourselves, routed through the servers we know of.
        val via = viaFor(post).joinToString("&") { "via=" + Uri.encode(it) }
        return "https://matrix.to/#/" + Uri.encode(post.roomId.value) + "/" + Uri.encode(eventId.value) + (if (via.isNotEmpty()) "?$via" else "")
    }

    /** Routing servers for a room we may not be in: the room ID's server and the author's server. */
    private fun viaFor(post: FeedPost): List<String> =
        listOf(post.roomId.value.substringAfter(':', ""), post.sender.value.substringAfter(':', ""))
            .filter { it.isNotEmpty() }
            .distinct()

    private fun followRequired(post: FeedPost) = FollowRequiredException(post.roomId, post.eventId?.value, viaFor(post))

    private suspend fun reference(post: FeedPost): PostFallback.RelatedPost {
        val eventId = post.eventId ?: throw SocialActionException("Post not sent yet")
        val via = permalinkFor(post)?.let { link ->
            runCatching { Uri.parse(link.replace("#/", "")).getQueryParameters("via") }.getOrNull()
        }.orEmpty().ifEmpty { viaFor(post) }
        val related = PostFallback.RelatedPost(
            eventId = eventId.value,
            roomId = post.roomId.value,
            sender = post.sender.value,
            displayname = post.senderName,
            via = via,
            content = post.contentJson?.let { runCatching { JSONObject(it) }.getOrNull() },
        )
        // The plain name only in the header lines: Element X drops a formatted name's custom emoji (inline images), and
        // Haven shows the formatted name there itself (the user link's mention pill)
        return related
    }

}

/** What an edit rebuilds from the editor's text, as Haven Desktop's postEdit TEXT_KEYS. */
private val EDIT_TEXT_KEYS = listOf(
    "body", "format", "formatted_body", "m.mentions", "m.relates_to", "m.new_content", "org.matrix.msc1767.text",
    Msc4501.BODY, Msc4501.FORMATTED_BODY, Msc4501.REMOVE_HEADER,
)
private val EDIT_MEDIA_MSGTYPES = setOf("m.image", "m.video", "m.audio", "m.file", "m.location")

fun FeedPost.eventOrTransactionId(): EventOrTransactionId =
    EventOrTransactionId.from(eventId, transactionId)

private const val MAX_RELATION_PAGES = 10
