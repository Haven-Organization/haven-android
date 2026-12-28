/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.share.impl

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.element.android.libraries.matrix.api.media.HavenSharedMedia
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrix.api.room.JoinedRoom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

/**
 * Haven: sends [HavenSharedMedia] to a room as the same media (its mxc: URI, or its encrypted file, and its thumbnail),
 * as forwarding does, rather than uploading the file again. Its size in pixels and length come from the shared file.
 */
internal object HavenMediaResend {
    suspend fun send(context: Context, room: JoinedRoom, media: HavenSharedMedia, file: Uri, caption: String?): Result<Unit> {
        val content = withContext(Dispatchers.IO) { contentOf(context, media, file, caption) }
        return room.sendRaw("m.room.message", content.toString())
            .map { }
            .onFailure { Timber.w(it, "Couldn't send shared media again in %s", room.roomId) }
    }

    private fun contentOf(context: Context, media: HavenSharedMedia, file: Uri, caption: String?): JSONObject {
        val mime = media.mimeType
        val msgtype = when {
            mime.startsWith("image/") -> "m.image"
            mime.startsWith("video/") -> "m.video"
            mime.startsWith("audio/") -> "m.audio"
            else -> "m.file"
        }
        val info = JSONObject().put("mimetype", mime)
        media.size?.let { info.put("size", it) }
        when (msgtype) {
            "m.image" -> imageSize(context, file)?.let { (w, h) -> info.put("w", w).put("h", h) }
            "m.video", "m.audio" -> addVideoInfo(context, file, info, video = msgtype == "m.video")
        }
        media.thumbnailSource?.let { thumbnail ->
            if (thumbnail.json != null) info.put("thumbnail_file", JSONObject(thumbnail.json!!)) else info.put("thumbnail_url", thumbnail.safeUrl)
        }
        val content = JSONObject().put("msgtype", msgtype)
        // A caption is the body, with the file's name beside it (MSC2530)
        val text = caption?.takeIf { it.isNotBlank() }
        content.put("body", text ?: media.filename)
        if (text != null) content.put("filename", media.filename)
        putSource(content, media.source)
        content.put("info", info)
        return content
    }

    private fun putSource(content: JSONObject, source: MediaSource) {
        val json = source.json
        if (json != null) content.put("file", JSONObject(json)) else content.put("url", source.safeUrl)
    }

    private fun imageSize(context: Context, file: Uri): Pair<Int, Int>? = runCatching {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(file)?.use { BitmapFactory.decodeStream(it, null, options) }
        options.outWidth.takeIf { it > 0 }?.let { it to options.outHeight }
    }.getOrNull()

    private fun addVideoInfo(context: Context, file: Uri, info: JSONObject, video: Boolean) {
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, file)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { info.put("duration", it) }
            if (video) {
                val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (w != null && h != null) {
                    val turned = rotation == 90 || rotation == 270
                    info.put("w", if (turned) h else w).put("h", if (turned) w else h)
                }
            }
        }
        runCatching { retriever.release() }
    }
}
