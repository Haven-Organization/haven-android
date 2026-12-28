/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrixmedia.api

import io.element.android.libraries.matrix.api.media.MediaSource

/**
 * Can be use with [coil3.compose.AsyncImage] to load a [MediaSource].
 * This will go internally through our CoilMediaFetcher.
 *
 * Example of usage:
 *  AsyncImage(
 *      model = MediaRequestData(mediaSource, MediaRequestData.Kind.Content),
 *      contentScale = ContentScale.Fit,
 *  )
 *
 */
data class MediaRequestData(
    val source: MediaSource?,
    val kind: Kind
) {
    sealed interface Kind {
        data object Content : Kind

        data class File(
            val fileName: String,
            val mimeType: String,
        ) : Kind

        /** Haven: [animated] asks the server for an animated thumbnail (MSC2705), for animated avatars. */
        data class Thumbnail(val width: Long, val height: Long, val animated: Boolean = false) : Kind {
            constructor(size: Long, animated: Boolean = false) : this(size, size, animated)
        }

        /**
         * Haven: a frame from the video itself, for videos sent without a thumbnail (like Haven Desktop shows them).
         * The video is downloaded (up to [MAX_VIDEO_FRAME_SOURCE_SIZE]) and a frame near its start is decoded.
         */
        data class VideoFrame(val mimeType: String?) : Kind
    }
}

/** Max width a thumbnail can have according to [the spec](https://spec.matrix.org/v1.10/client-server-api/#thumbnails). */
const val MAX_THUMBNAIL_WIDTH = 800L

/** Max height a thumbnail can have according to [the spec](https://spec.matrix.org/v1.10/client-server-api/#thumbnails). */
const val MAX_THUMBNAIL_HEIGHT = 600L

/** Haven: the largest video [MediaRequestData.Kind.VideoFrame] downloads to grab a frame from. */
const val MAX_VIDEO_FRAME_SOURCE_SIZE = 50L * 1024 * 1024
