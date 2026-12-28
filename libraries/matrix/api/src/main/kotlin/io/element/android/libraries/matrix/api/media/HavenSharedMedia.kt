/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.api.media

import android.content.Intent
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Haven: the Matrix media a file shared from Haven's media viewer already is, sent along with it (as an extra of the
 * share intent) so that sharing it to a room in Haven sends the same media again rather than uploading it anew.
 */
@Parcelize
data class HavenSharedMedia(
    val source: MediaSource,
    val thumbnailSource: MediaSource?,
    val mimeType: String,
    val filename: String,
    val size: Long?,
) : Parcelable {
    companion object {
        private const val EXTRA = "io.element.android.haven.SHARED_MEDIA"

        fun Intent.putHavenSharedMedia(media: HavenSharedMedia): Intent = putExtra(EXTRA, media)

        fun Intent.havenSharedMedia(): HavenSharedMedia? = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                getParcelableExtra(EXTRA, HavenSharedMedia::class.java)
            } else {
                @Suppress("DEPRECATION")
                getParcelableExtra<HavenSharedMedia>(EXTRA)
            }
        }.getOrNull()
    }
}
