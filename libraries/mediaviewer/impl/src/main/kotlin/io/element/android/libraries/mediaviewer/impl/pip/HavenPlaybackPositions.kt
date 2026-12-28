/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.impl.pip

import android.net.Uri
import java.util.concurrent.ConcurrentHashMap

/**
 * Haven: where the media viewer's players are up to, by what they play, so a video sent to Picture-in-Picture (or audio
 * sent to play in the background) carries on from there.
 */
internal object HavenPlaybackPositions {
    private val positions = ConcurrentHashMap<String, Long>()

    operator fun set(uri: Uri, positionMs: Long) {
        positions[uri.toString()] = positionMs
    }

    operator fun get(uri: Uri): Long = positions[uri.toString()] ?: 0L

    /** The audio file the media viewer is playing, if any: leaving the viewer hands it to the background player. */
    @Volatile
    var playingAudio: Uri? = null

    fun forget(uri: Uri) {
        positions.remove(uri.toString())
    }
}
