/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.api

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.media.MediaSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Haven: a video playing in Picture-in-Picture, handed back to the media viewer when its Fullscreen button is tapped.
 *
 * The Picture-in-Picture player is its own activity, so the video goes back through here: it asks for the room to be
 * opened, and the room's flow opens the viewer on the video ([takeReopen]), which carries on from where it got to
 * ([takeResumePosition]).
 */
object HavenVideoPip {
    /** A video to open in the media viewer, as it was opened before going to Picture-in-Picture. */
    data class Video(
        val sessionId: SessionId,
        val roomId: RoomId,
        val eventId: EventId?,
        val mode: MediaViewerEntryPoint.MediaViewerMode,
        val mediaInfo: MediaInfo,
        val mediaSource: MediaSource,
        val thumbnailSource: MediaSource?,
        val blurHash: String?,
    )

    private val reopen = MutableStateFlow<Video?>(null)

    /** The video waiting to be opened in the viewer, if any. */
    val reopenRequests: StateFlow<Video?> = reopen.asStateFlow()

    private val resumePositions = ConcurrentHashMap<String, Long>()

    /** Opens [video] back up in the viewer, at [positionMs], once its room is shown. */
    fun requestReopen(video: Video, positionMs: Long) {
        resumePositions[video.mediaSource.safeUrl] = positionMs
        reopen.value = video
    }

    /** Takes the video waiting to be opened in [roomId] of [sessionId], so only one viewer opens it. */
    fun takeReopen(sessionId: SessionId, roomId: RoomId): Video? {
        val video = reopen.value ?: return null
        if (video.sessionId != sessionId || video.roomId != roomId) return null
        return video.takeIf { reopen.compareAndSet(it, null) }
    }

    /** Where the player should start [mediaSourceUrl] (in ms), when it comes back from Picture-in-Picture; once. */
    fun takeResumePosition(mediaSourceUrl: String): Long? = resumePositions.remove(mediaSourceUrl)
}
