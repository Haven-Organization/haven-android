/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.timeline.components.event.webxdc

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.widgets.api.WebxdcCover
import io.element.android.features.widgets.api.readWebxdcCover
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.media.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/** A game's cover, ready to show: its name and icon, and the icon as an image. */
class WebxdcTimelineCover(
    val cover: WebxdcCover,
    val image: ImageBitmap?,
)

/**
 * Haven: the covers of the games in the timeline, read once each (by the file's mxc:// URI, like Desktop's coverCache),
 * so a game scrolled past and back doesn't download again.
 */
@SingleIn(SessionScope::class)
@Inject
class WebxdcCovers(
    private val matrixClient: MatrixClient,
) {
    private val covers = LruCache<String, WebxdcTimelineCover>(64)
    private val mutex = Mutex()

    fun cached(source: MediaSource): WebxdcTimelineCover? = covers.get(source.safeUrl)

    /** Downloads the game (from the media cache when it's there) and reads its cover. Null when it can't. */
    suspend fun load(source: MediaSource, mimeType: String?, filename: String?): WebxdcTimelineCover? = mutex.withLock {
        covers.get(source.safeUrl)?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            val media = matrixClient.matrixMediaLoader.downloadMediaFile(source, mimeType, filename).getOrElse {
                Timber.w(it, "webxdc: couldn't download the game for its cover")
                return@withContext null
            }
            val cover = media.use { readWebxdcCover(File(it.path())) } ?: return@withContext null
            val image = cover.icon?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
            WebxdcTimelineCover(cover, image).also { covers.put(source.safeUrl, it) }
        }
    }
}
