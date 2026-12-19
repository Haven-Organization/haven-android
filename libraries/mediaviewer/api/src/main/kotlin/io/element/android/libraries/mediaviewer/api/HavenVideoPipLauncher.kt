/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.api

/**
 * Haven: with the "Play videos in Picture-in-Picture" setting on, a video tapped in the timeline plays straight in the
 * Picture-in-Picture window, without opening the media viewer first.
 */
fun interface HavenVideoPipLauncher {
    /**
     * Plays [video] in Picture-in-Picture if the setting is on and Picture-in-Picture can be used, [aspectRatio] (width / height)
     * being the window's shape until the video starts. False when it isn't played that way: open the viewer instead.
     */
    fun playIfAutomatic(video: HavenVideoPip.Video, aspectRatio: Float?): Boolean
}
